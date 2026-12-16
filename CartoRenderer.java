package realms;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** One independent, network-isolated Mapnik worker per open planet. */
final class CartoRenderer implements AutoCloseable {
    private static final String IMAGE="realms-carto:5.9.0-r1";
    private static final Path STYLE=Dirs.web().resolveSibling("carto").toAbsolutePath();
    private final GeoDb db;
    private final boolean ocean;
    private final File log;
    private volatile Process worker;
    private volatile boolean closed;
    private DataInputStream in;
    private BufferedWriter out;
    private long version=-1, retryAfter;
    volatile String status="Starting OpenStreetMap Carto…";

    CartoRenderer(GeoDb db,PlanetMeta meta,Path dir){
        this.db=db;
        ocean=meta.isOceanWorld();
        log=dir.resolve("carto.log").toFile();
    }

    private ProcessBuilder docker(String... args){
        var cmd=new ArrayList<String>();
        cmd.add("docker");
        Collections.addAll(cmd,args);
        return new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.appendTo(log));
    }

    private void start() throws Exception {
        if(!Files.isRegularFile(STYLE.resolve("project.xml"))) throw new IOException("Missing Carto XML");
        status="Checking Docker Desktop…";
        Process inspect=docker("image","inspect",IMAGE).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if(!inspect.waitFor(20,TimeUnit.SECONDS)){inspect.destroyForcibly();throw new IOException("Docker timeout");}
        if(inspect.exitValue()!=0){
            status="Preparing Mapnik and PostGIS for first use. This may take several minutes…";
            Process build=docker("build","-t",IMAGE,STYLE.resolve("renderer").toString())
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log)).start();
            if(!build.waitFor(20,TimeUnit.MINUTES)){build.destroyForcibly();throw new IOException("Build timed out");}
            if(build.exitValue()!=0) throw new IOException("Docker build failed");
        }
        if(closed) throw new IOException("Planet closed");
        worker=docker("run","--rm","-i","--network=none","-v",STYLE+":/style:ro",IMAGE).start();
        in=new DataInputStream(new BufferedInputStream(worker.getInputStream()));
        out=new BufferedWriter(new OutputStreamWriter(worker.getOutputStream(),StandardCharsets.UTF_8));
        version=-1;
    }

    static void snapshot(GeoDb db,Writer out) throws Exception {
        out.write(Osm.HEAD+Osm.OSM_OPEN);
        try(var conn=db.conn();var stmt=conn.createStatement()){
            for(String table:List.of("nodes","ways","relations")){
                try(var rows=stmt.executeQuery("SELECT id FROM "+table+" WHERE visible ORDER BY id")){
                    while(rows.next()){
                        var ids=new ArrayList<Long>();
                        ids.add(rows.getLong(1));
                        while(ids.size()<1000&&rows.next())ids.add(rows.getLong(1));
                        var elements=switch(table){
                            case "nodes" -> db.nodes(ids);
                            case "ways" -> db.ways(ids);
                            default -> db.relations(ids);
                        };
                        var buf=new StringBuilder();
                        for(Elem e:elements) Osm.xmlElem(buf,e,db);
                        out.write(buf.toString());
                    }
                }
            }
        }
        out.write("</osm>\n");
    }

    private String line() throws IOException {
        StringBuilder s=new StringBuilder();
        for(int i=0;i<32;i++){
            int b=in.read();
            if(b<0)throw new EOFException("Mapnik exited");
            if(b=='\n')return s.toString();
            s.append((char)b);
        }
        throw new IOException("Invalid worker response");
    }

    synchronized byte[] render(int z,int x,int y) throws Exception {
        if(closed||System.currentTimeMillis()<retryAfter)throw new ApiError(503,status);
        try{
            if(worker==null||!worker.isAlive())start();
            long current=db.dataVersion.get();
            if(version!=current){
                status="Importing this planet into PostGIS…";
                out.write(ocean?"load 1\n":"load 0\n");
                snapshot(db,out);
                out.flush();
                if(!line().equals("ready"))throw new IOException("Import failed");
                version=current;
            }
            out.write(z+" "+x+" "+y+"\n");
            out.flush();
            int length=Integer.parseInt(line());
            if(length<8||length>4000000)throw new IOException("Invalid PNG length");
            byte[] png=new byte[length];
            in.readFully(png);
            status="OpenStreetMap Carto 5.9.0 · Mapnik";
            return png;
        }catch(Exception e){
            if(worker!=null)worker.destroy();
            retryAfter=System.currentTimeMillis()+15000;
            status="Carto unavailable. Start Docker Desktop in Linux container mode and reload. See carto.log.";
            try(var writer=new PrintStream(new FileOutputStream(log,true))){e.printStackTrace(writer);}
            throw new ApiError(503,status);
        }
    }

    public void close(){
        closed=true;
        if(worker!=null)worker.destroy();
    }
}
