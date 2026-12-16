package realms;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** One private, local Mapnik worker per open planet. */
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
    private volatile long version=-1, retryAfter;
    private final java.util.concurrent.atomic.AtomicBoolean warming=new java.util.concurrent.atomic.AtomicBoolean();
    private final TileRenderer preview;
    private final Runnable ready;
    private static final boolean WINDOWS=System.getProperty("os.name").startsWith("Windows");
    private NativeCarto nativeSession;
    volatile String status="OpenStreetMap Carto · Local cache";

    CartoRenderer(GeoDb db,PlanetMeta meta,Path dir,Runnable ready){
        this.ready=ready;
        preview=new TileRenderer(db,meta);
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
        status="Local preview · Checking Docker Desktop…";
        Process info;
        try{info=docker("info","--format","{{.OSType}}").start();}
        catch(IOException e){throw new IOException("Docker CLI missing. Install Docker Desktop for Carto.",e);}
        if(!info.waitFor(15,TimeUnit.SECONDS)){info.destroyForcibly();throw new IOException("Docker did not respond.");}
        if(info.exitValue()!=0)throw new IOException("Docker engine is offline. Start Docker Desktop for Carto.");
        if(!new String(info.getInputStream().readAllBytes(),StandardCharsets.UTF_8).trim().equals("linux"))
            throw new IOException("Switch Docker Desktop to Linux containers.");
        Process inspect=docker("image","inspect",IMAGE).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if(!inspect.waitFor(20,TimeUnit.SECONDS)){inspect.destroyForcibly();throw new IOException("Docker timeout");}
        if(inspect.exitValue()!=0){
            status="Local preview · Preparing Mapnik and PostGIS for first use. This may take several minutes…";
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

    record Tile(byte[] data,boolean carto){}
    volatile boolean failed;
    void retry(){retryAfter=0;failed=false;}

    // Serve an uncached preview during first-time setup. Never put it in the Carto cache.
    Tile tile(int z,int x,int y)throws Exception{
        if(version==db.dataVersion.get()&&worker!=null&&worker.isAlive()&&!failed){
            try{return new Tile(render(z,x,y),true);}
            catch(ApiError ignored){ /* reported by /carto-status */ }
        }
        if(!closed&&System.currentTimeMillis()>=retryAfter&&warming.compareAndSet(false,true)){
            Thread.startVirtualThread(()->{
                try{render(z,x,y);if(!closed)ready.run();}
                catch(Exception e){if(!closed)System.err.println(e);}
                finally{warming.set(false);}
            });
        }
        return new Tile(preview.render(z,x,y),false);
    }

    private record Key(int z,int x,int y) {}
    private final LinkedHashMap<Key,byte[]> recent=new LinkedHashMap<>(128,.75f,true);
    private synchronized byte[] render(int z,int x,int y) throws Exception {
        if(closed||System.currentTimeMillis()<retryAfter)throw new ApiError(503,status);
        try{
            if(WINDOWS){
                if(nativeSession==null){
                    status="Local preview · Starting bundled PostGIS…";
                    nativeSession=new NativeCarto(STYLE,log);
                    nativeSession.start();
                }
                if(worker==null||!worker.isAlive())version=-1;
            }else if(worker==null||!worker.isAlive())start();
            long current=db.dataVersion.get();
            if(version!=current){
                recent.clear();
                status="Local preview · Loading planet into Carto…";
                if(WINDOWS){
                    worker=nativeSession.load(db,ocean);
                    in=new DataInputStream(new BufferedInputStream(worker.getInputStream()));
                    out=new BufferedWriter(new OutputStreamWriter(worker.getOutputStream(),StandardCharsets.UTF_8));
                }else{
                    out.write(ocean?"load 1\n":"load 0\n");
                    snapshot(db,out);
                    out.flush();
                }
                if(!line().equals("ready"))throw new IOException("Import failed");
                version=current;
            }
            var key=new Key(z,x,y);
            if(recent.containsKey(key))return recent.get(key);
            int side=WINDOWS && z>0 ? 2 : 1;
            int left=x-x%side,top=y-y%side;
            out.write(z+" "+left+" "+top+"\n");
            out.flush();
            for(int j=0;j<side;j++)for(int i=0;i<side;i++){
                int length=Integer.parseInt(line());
                if(length<8||length>4000000)throw new IOException("Invalid PNG length");
                byte[] part=new byte[length];
                in.readFully(part);
                recent.put(new Key(z,left+i,top+j),part);
                if(recent.size()>128)recent.pollFirstEntry();
            }
            byte[] png=recent.get(key);
            failed=false;
            status="OpenStreetMap Carto 5.9.0 · Mapnik";
            return png;
        }catch(Exception e){
            if(nativeSession!=null){nativeSession.close();nativeSession=null;}
            if(worker!=null)worker.destroy();
            retryAfter=System.currentTimeMillis()+60000;
            failed=true;
            version=-1;
            status="Local preview · "+(e instanceof EOFException?"Mapnik stopped. Check this planet’s carto.log.":e.getMessage());
            try(var writer=new PrintStream(new FileOutputStream(log,true))){e.printStackTrace(writer);}
            throw new ApiError(503,status);
        }
    }

    public void close(){
        closed=true;
        if(worker!=null)worker.destroy();
        if(WINDOWS)synchronized(this){if(nativeSession!=null)nativeSession.close();}
    }
}
