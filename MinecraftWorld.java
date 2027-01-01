package realms;

import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

final class MinecraftWorld implements AutoCloseable {
    static final double R = 6378137, WIDTH = Math.PI*2*R;
    static final String MOD = "Realms-Bridge-26.2.jar";
    static double lon(double x) { return Math.toDegrees(x/R); }
    static double lat(double z) { return -Math.toDegrees(Math.atan(Math.sinh(z/R))); }
    static final Pattern REGION = Pattern.compile("(-?[0-9]{1,5}),(-?[0-9]{1,5})[.]png");
    static final Pattern CHUNK = Pattern.compile("(-?[0-9]{1,7}),(-?[0-9]{1,7})[.]bin");


    static void link(Path planet,PlanetMeta meta,Path day) throws IOException {
        try(var files=Files.list(day)) {
            var first=files.map(f->REGION.matcher(f.getFileName().toString())).filter(m->m.matches())
                .min(Comparator.comparingDouble(m->Math.hypot(Integer.parseInt(m.group(1))+.5,Integer.parseInt(m.group(2))+.5)));
            if(first.isPresent()){
                var m=first.get();
                meta.lon=lon(Integer.parseInt(m.group(1))*512+256);
                meta.lat=lat(Integer.parseInt(m.group(2))*512+256);
                meta.save(planet);
            }
        }
        Files.writeString(planet.resolve("journeymap.path"),day.toString());
    }

    final Path day, samples;
    Path survey;
    MinecraftScan.Bounds area=MinecraftScan.Bounds.ALL;
    final GeoDb db;
    final long owner;
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().daemon().name("JourneyMap").factory());
    volatile String status="Waiting for the bridge";
    private final Set<String> done=new HashSet<>();
    MinecraftWorld(Path day, GeoDb db,long owner) {
        this.day=day; samples=day.resolveSibling("realms-water"); this.db=db; this.owner=owner;
    }
    void start() {
        worker.scheduleWithFixedDelay(()->{
            try { sync(); } catch(Exception e) { status="Sync paused • check JourneyMap folder"; e.printStackTrace(); }
        },0,10,TimeUnit.SECONDS);
    }
    public void close() {
        worker.shutdownNow();
        synchronized(this) { synchronized(cache){cache.clear();} }
    }

    private record Entry(long updated,BufferedImage image){}
    private final Map<Path,Entry> cache=new LinkedHashMap<>(32,.75f,true){
        protected boolean removeEldestEntry(Map.Entry<Path,MinecraftWorld.Entry> e){return size()>32;}
    };
    private BufferedImage region(Path file) throws IOException {
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) return null;
        long stamp=Files.getLastModifiedTime(file).toMillis();
        Entry old;
        synchronized(cache){old=cache.get(file);}
        if(old!=null && old.updated==stamp)return old.image;
        try(var stream=ImageIO.createImageInputStream(file.toFile())){
            var reader=ImageIO.getImageReadersByFormatName("png").next();
            try {
                reader.setInput(stream);
                if(reader.getWidth(0)!=512 || reader.getHeight(0)!=512)return null;
                BufferedImage image=reader.read(0);
                synchronized(cache){cache.put(file,new Entry(stamp,image));}
                return image;
            } finally {reader.dispose();}
        } catch(IOException e){return old==null?null:old.image;}
    }
    byte[] tile(int zoom,int x,int y) throws IOException {
        BufferedImage out=new BufferedImage(256,256,BufferedImage.TYPE_INT_ARGB);
        double span=WIDTH/(1<<zoom),left=x*span-WIDTH/2,top=y*span-WIDTH/2;
        Graphics2D g=out.createGraphics();
        g.setColor(new Color(0xaad3df));g.fillRect(0,0,256,256);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        try {
            for(int i=(int)Math.floor(left/512);i*512<left+span;i++)
                for(int j=(int)Math.floor(top/512);j*512<top+span;j++){
                    String name=i+","+j+".png";
                    double scale=256/span;
                    var transform=new AffineTransform(scale,0,0,scale,(i*512-left)*scale,(j*512-top)*scale);
                    if(survey!=null){
                        var saved=region(survey.resolve(name));
                        if(saved!=null)g.drawImage(saved,transform,null);
                    }
                    if(!day.equals(survey)){
                        var image=region(day.resolve(name));
                        if(image!=null)g.drawImage(image,transform,null);
                    }
                }
        } finally {g.dispose();}
        var bytes=new ByteArrayOutputStream();
        ImageIO.write(out,"png",bytes);
        return area.ocean(bytes.toByteArray(),zoom,x,y);
    }

    record Chunk(String name,int x,int z,byte[] cells){}
    private final Set<String> repaired=new HashSet<>();
    private boolean checked;
    private long placesVersion=-1;
    synchronized void sync() throws Exception {
        if(!checked){MinecraftWater.upgrade(db,owner);checked=true;}
        if(day.equals(survey)){
            status="Saved Overworld • 1 block = 1 m";return;
        }
        if(!Files.isDirectory(day)){status="JourneyMap day folder offline";return;}
        long version=db.dataVersion.get();
        if(version!=placesVersion || !Files.isRegularFile(samples.resolve(realms.LocationIndex.FILE))){
            try{MinecraftPlaces.publish(db,samples);placesVersion=version;}
            catch(Exception e){System.err.println("Minecraft location export: "+e);}
        }
        if(!Files.isDirectory(samples)){status="Imagery only • visit chunks with the bridge";return;}
        if(done.isEmpty())try(var c=db.conn();var s=c.createStatement();var rows=s.executeQuery("SELECT filename FROM mc_chunks")){
            while(rows.next())done.add(rows.getString(1));
        }
        collect(samples,false);
        Path ramps=samples.resolve("ramps");
        if(Files.isDirectory(ramps))collect(ramps,true);
        status=done.size()+" chunks surveyed • 1 block = 1 m";
    }
    private void collect(Path folder,boolean patch)throws Exception{
        var processed=patch?repaired:done;
        List<Chunk> batch=new ArrayList<>();
        try(var files=Files.newDirectoryStream(folder,"*.bin")){
            for(Path file:files){
                if(worker.isShutdown())return;
                String name=file.getFileName().toString();
                var m=CHUNK.matcher(name);
                if(processed.contains(name)||(patch&&!done.contains(name))||!m.matches()||!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)!=256)continue;
                int x=Integer.parseInt(m.group(1)), z=Integer.parseInt(m.group(2));
                if(Math.max(Math.abs(x),Math.abs(z))>=1252344 || !area.intersects(x*16,z*16,16))continue;
                byte[] cells=Files.readAllBytes(file);
                if(cells.length!=256)continue;
                batch.add(new Chunk(name,x,z,cells));
                if(batch.size()==512)break;
            }
        }
        if(!batch.isEmpty()&&!worker.isShutdown()){
            MinecraftScan.importSaved(db,owner,batch);
            for(Chunk c:batch)processed.add(c.name);
        }
    }
}
