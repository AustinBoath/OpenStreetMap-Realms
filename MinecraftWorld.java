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
import javax.swing.*;

final class MinecraftWorld implements AutoCloseable {
    static final double R = 6378137, WIDTH = Math.PI*2*R;
    static final String MOD = "Realms-Bridge-26.2.jar";
    static double lon(double x) { return Math.toDegrees(x/R); }
    static double lat(double z) { return -Math.toDegrees(Math.atan(Math.sinh(z/R))); }
    static final Pattern REGION = Pattern.compile("(-?[0-9]{1,5}),(-?[0-9]{1,5})[.]png");
    static final Pattern CHUNK = Pattern.compile("(-?[0-9]{1,7}),(-?[0-9]{1,7})[.]bin");

    static Path choose(Component parent) {
        String home=System.getProperty("user.home");
        String app=System.getenv("APPDATA");
        Path game=app!=null ? Path.of(app,".minecraft") : Path.of(home,
            System.getProperty("os.name").contains("Mac")?"Library/Application Support/minecraft":".minecraft");
        while(true) {
            int action=JOptionPane.showOptionDialog(parent,
                "Minecraft Java 26.2 • Fabric + Fabric API + JourneyMap 6.0.12\n\n"+
                "1. Save the bridge in your instance’s mods folder and restart Minecraft.\n"+
                "2. Explore the Overworld and let JourneyMap save its day map.\n"+
                "3. Link journeymap/data/sp or mp → world → Overworld → day.\n\n"+
                "Realms reads local imagery and imports surface features.\n"+
                "Water and roads import once per chunk. Existing edits are preserved.",
                "Connect JourneyMap",JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,null,
                new String[]{"Save Fabric mod…","Link day folder…","Cancel"},"Link day folder…");
            if(action<0 || action==2)return null;
            JFileChooser fc=new JFileChooser(game.resolve(action==0?"mods":"journeymap/data").toFile());
            fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if(fc.showOpenDialog(parent)!=JFileChooser.APPROVE_OPTION)continue;
            Path dir=fc.getSelectedFile().toPath().toAbsolutePath();
            try {
                if(action==0) {
                    try(var in=MinecraftWorld.class.getResourceAsStream("/"+MOD)) {
                        if(in==null)throw new IOException("Bridge missing from this build.");
                        Files.copy(in,dir.resolve(MOD));
                    }
                    JOptionPane.showMessageDialog(parent,"Saved "+MOD+". Restart Minecraft to start mapping.");
                } else {
                    if(!dir.getFileName().toString().equals("day"))dir=dir.resolve("day");
                    if(!Files.isDirectory(dir))throw new IOException("Select the Overworld day folder.");
                    return dir;
                }
            } catch(IOException e) { JOptionPane.showMessageDialog(parent,e.toString()); }
        }
    }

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
        protected boolean removeEldestEntry(Map.Entry<Path,Entry> e){return size()>32;}
    };
    private BufferedImage region(int x,int z) throws IOException {
        Path file=day.resolve(x+","+z+".png");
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
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        try {
            for(int i=(int)Math.floor(left/512);i*512<left+span;i++)
                for(int j=(int)Math.floor(top/512);j*512<top+span;j++){
                    var image=region(i,j);
                    if(image==null)continue;
                    double scale=256/span;
                    g.drawImage(image,new AffineTransform(scale,0,0,scale,(i*512-left)*scale,(j*512-top)*scale),null);
                }
        } finally {g.dispose();}
        var bytes=new ByteArrayOutputStream();
        ImageIO.write(out,"png",bytes);
        return bytes.toByteArray();
    }

    record Chunk(String name,int x,int z,byte[] cells){}
    synchronized void sync() throws Exception {
        if(!Files.isDirectory(day)){status="JourneyMap day folder offline";return;}
        if(!Files.isDirectory(samples)){status="Imagery only • visit chunks with the bridge";return;}
        if(done.isEmpty())try(var c=db.conn();var s=c.createStatement();var rows=s.executeQuery("SELECT filename FROM mc_chunks")){
            while(rows.next())done.add(rows.getString(1));
        }
        List<Chunk> batch=new ArrayList<>();
        try(var files=Files.newDirectoryStream(samples,"*.bin")){
            for(Path file:files){
                if(worker.isShutdown())return;
                String name=file.getFileName().toString();
                var m=CHUNK.matcher(name);
                if(done.contains(name)||!m.matches()||!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)!=256)continue;
                int x=Integer.parseInt(m.group(1)), z=Integer.parseInt(m.group(2));
                if(Math.max(Math.abs(x),Math.abs(z))>=1252344)continue;
                byte[] cells=Files.readAllBytes(file);
                if(cells.length!=256)continue;
                batch.add(new Chunk(name,x,z,cells));
                if(batch.size()==512)break;
            }
        }
        if(!batch.isEmpty()){
            db.bulkLoad(owner,"Minecraft • JourneyMap surface survey",b->{
                try(var insert=b.transaction().prepareStatement("INSERT INTO mc_chunks VALUES(?,?)");
                    var find=b.transaction().prepareStatement("SELECT cells FROM mc_chunks WHERE filename=?")){
                    for(Chunk chunk:batch){
                        if(worker.isShutdown())throw new InterruptedException();
                        insert.setString(1,chunk.name);insert.setBytes(2,chunk.cells);insert.executeUpdate();
                        MinecraftWater.draw(b,chunk,find);
                    }
                    MinecraftRoads.scan(b,batch,find);
                }
            });
            for(Chunk c:batch)done.add(c.name);
        }
        status=done.size()+" chunks surveyed • 1 block = 1 m";
    }
}
