package realms;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Windows rendering session. Only the disposable PostGIS mirror lives in temp. */
final class NativeCarto implements AutoCloseable {
    private final Path style,bin,work,data;
    private final File log;
    private final Map<String,String> connection;
    private final Thread shutdown;
    private Process renderer;
    private boolean closed;

    NativeCarto(Path style,File log) throws IOException {
        this.style=style;
        this.log=log;
        bin=style.resolveSibling("native");
        String port;
        try(ServerSocket socket=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){
            port=Integer.toString(socket.getLocalPort());
        }
        connection=Map.of("PGHOST","127.0.0.1","PGPORT",port,"PGUSER","realms",
            "PGPASSWORD",UUID.randomUUID().toString(),"PGCLIENTENCODING","UTF8",
            "PGCONNECT_TIMEOUT","5","PGSSLMODE","disable");
        work=Files.createTempDirectory("realms-carto-");
        data=work.resolve("pgdata");
        shutdown=new Thread(this::close,"stop-realm-postgis");
        Runtime.getRuntime().addShutdownHook(shutdown);
    }

    private ProcessBuilder command(String name,String... args){
        Path exe=bin.resolve(name+".exe");
        List<String> cmd=new ArrayList<>();
        cmd.add(exe.toString());
        Collections.addAll(cmd,args);
        var pb=new ProcessBuilder(cmd).directory(style.toFile()).redirectError(ProcessBuilder.Redirect.appendTo(log));
        var env=pb.environment();
        env.keySet().removeIf(k->k.regionMatches(true,0,"PG",0,2));
        env.putAll(connection);
        env.put("PATH",exe.getParent()+";"+env.getOrDefault("SystemRoot","C:\\Windows")+"\\System32");
        Path proj=name.startsWith("pg/")?bin.resolve("pg/share/contrib/postgis-3.7/proj"):exe.getParent();
        env.put("PROJ_DATA",proj.toString());
        env.put("PROJ_LIB",proj.toString());
        env.put("PROJ_NETWORK","OFF");
        return pb;
    }
    private void run(String exe,String... args)throws Exception{
        Process p=command(exe,args).redirectOutput(ProcessBuilder.Redirect.appendTo(log)).start();
        p.getOutputStream().close();
        try{
            long timeout=exe.endsWith("osm2pgsql")?1200:exe.endsWith("psql")?600:120;
            if(!p.waitFor(timeout,TimeUnit.SECONDS))
                throw new IOException(exe+" timed out after "+timeout+" seconds. Check carto.log for the last completed stage.");
            if(p.exitValue()!=0)throw new IOException(exe+" failed ("+p.exitValue()+"). See carto.log.");
        }finally{if(p.isAlive())p.destroyForcibly();}
    }
    private void sql(String query)throws Exception{
        Path file=work.resolve("create.sql");
        Files.writeString(file,query);
        run("pg/bin/psql","-X","-v","ON_ERROR_STOP=1","-d","gis","-f",file.toString());
    }

    synchronized void start()throws Exception{
        if(closed)throw new IOException("Closed session");
        Path secret=work.resolve("init.pass");
        try{
            Files.writeString(secret,connection.get("PGPASSWORD")+"\n");
            run("pg/bin/initdb","-D",data.toString(),"-U","realms","--auth=scram-sha-256",
                "--pwfile="+secret,"--encoding=UTF8","--locale=C","--no-sync");
        }finally{Files.deleteIfExists(secret);}
        run("pg/bin/pg_ctl","-D",data.toString(),"-l",work.resolve("postgres.log").toString(),
            "-o","-F -h 127.0.0.1 -p "+connection.get("PGPORT")+" -c jit=off -c shared_buffers=32MB","-w","start");
        run("pg/bin/createdb","gis");
        sql("""
            CREATE EXTENSION postgis;
            CREATE EXTENSION hstore;
            CREATE TABLE icesheet_polygons(way geometry(Geometry,3857));
            CREATE TABLE icesheet_outlines(way geometry(Geometry,3857),ice_edge text);
            CREATE TABLE ne_110m_admin_0_boundary_lines_land(way geometry(Geometry,3857));
            CREATE TABLE water_polygons(way geometry(Geometry,3857));
            CREATE INDEX ON water_polygons USING gist(way);
            CREATE VIEW simplified_water_polygons AS SELECT way FROM water_polygons;
            """);
        run("pg/bin/psql","-X","-v","ON_ERROR_STOP=1","-d","gis","-f","functions.sql");
    }

    synchronized void mirror(GeoDb db,boolean ocean)throws Exception{
        if(closed)throw new IOException("Closed session");
        stopRenderer();
        Path xml=work.resolve("world.osm");
        try{
            try(var output=Files.newBufferedWriter(xml,StandardCharsets.UTF_8)){CartoRenderer.snapshot(db,output);}
            run("osm/osm2pgsql","--create","-G","--hstore","--style","openstreetmap-carto.style",
                "--tag-transform-script","openstreetmap-carto.lua","-C","128","-d","gis",
                "-H","127.0.0.1","-P",connection.get("PGPORT"),"-U","realms",xml.toString());
        }finally{Files.deleteIfExists(xml);}
        if(!ocean)sql("TRUNCATE water_polygons");
        if(ocean)sql("""
            BEGIN;
            TRUNCATE water_polygons;
            WITH edges AS (
                SELECT way FROM planet_osm_line WHERE "natural"='coastline'
                UNION ALL SELECT ST_Boundary(way) FROM planet_osm_polygon WHERE "natural"='coastline'
            ), land AS (SELECT ST_BuildArea(ST_Node(ST_Collect(way))) AS geom FROM edges)
            INSERT INTO water_polygons
            SELECT ST_Subdivide(ST_Difference(ST_MakeEnvelope(-20037508.35,-20037508.35,
                20037508.35,20037508.35,3857),COALESCE(geom,ST_GeomFromText('POLYGON EMPTY',3857))),512)
            FROM land;
            COMMIT;
            """);
    }
    synchronized Process load(GeoDb db,boolean ocean)throws Exception{
        mirror(db,ocean);
        renderer=command("mapnik/realms-mapnik").start();
        return renderer;
    }

    private void stopRenderer()throws Exception{
        if(renderer==null)return;
        if(renderer.isAlive()){
            renderer.getOutputStream().close();
            if(!renderer.waitFor(3,TimeUnit.SECONDS))renderer.destroyForcibly();
        }
        renderer=null;
    }
    public synchronized void close(){
        if(closed)return;
        closed=true;
        try{
            try{stopRenderer();}catch(Exception ignored){if(renderer!=null)renderer.destroyForcibly();}
            if(Files.exists(data.resolve("postmaster.pid")))
                run("pg/bin/pg_ctl","-D",data.toString(),"-m","fast","-w","stop");
            Path pgLog=work.resolve("postgres.log");
            if(Files.exists(pgLog))try(var stream=new FileOutputStream(log,true)){Files.copy(pgLog,stream);}
            PlanetManager.deleteTree(work);
        }catch(Exception e){System.err.println("Carto shutdown "+e);}
        try{Runtime.getRuntime().removeShutdownHook(shutdown);}catch(IllegalStateException ignored){}
    }
}
