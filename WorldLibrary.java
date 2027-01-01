package realms;
import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** An entry costs no database, file handle or server until opened. */
final class WorldLibrary {
    static final String FOLDER="OpenStreetMap-Realms";
    final Path saves, prefs;
    final Map<String,Path> paths=new java.util.concurrent.ConcurrentHashMap<>();
    WorldLibrary(Path saves, Path prefs){this.saves=saves;this.prefs=prefs;}
    static String key(String name){
        return "mc@"+UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    List<PlanetMeta> discover()throws IOException{
        List<PlanetMeta> worlds=new ArrayList<>();
        if(!Files.isDirectory(saves))return worlds;
        try(var stream=Files.list(saves)){
            for(Path save:stream.sorted().toList()){
                if(!Files.isDirectory(save,NOFOLLOW_LINKS)||!Files.isRegularFile(save.resolve("level.dat"),NOFOLLOW_LINKS))continue;
                String name=save.getFileName().toString(), id=key(name);
                Path d=save.resolve(FOLDER);
                if(Files.exists(d,NOFOLLOW_LINKS)&&!Files.isDirectory(d,NOFOLLOW_LINKS))continue;
                PlanetMeta p;
                if(Files.exists(d)){
                    try{p=PlanetMeta.load(d);if(!p.minecraft())continue;}
                    catch(Exception e){System.err.println("Invalid Realms map "+d);continue;}
                }else{
                    p=new PlanetMeta();p.type="MINECRAFT";p.name=name;p.port=0;p.created=0;
                }
                paths.put(id,d);p.id=id;worlds.add(p);
            }
        }
        return worlds;
    }
    boolean pending(String id){return paths.containsKey(id)&&!Files.exists(paths.get(id),NOFOLLOW_LINKS);}
    Path mark(String id,String ext){return prefs.resolve(key(id)+ext);}
    boolean pinned(String id){return Files.exists(mark(id,".pin"));}
    void pin(String id)throws IOException{
        Files.createDirectories(prefs);
        if(!Files.deleteIfExists(mark(id,".pin")))Files.createFile(mark(id,".pin"));
    }
    void opened(String id){
        try{Files.createDirectories(prefs);Files.writeString(mark(id,".time"),Long.toString(System.currentTimeMillis()));}
        catch(IOException e){System.err.println(e);}
    }
    void sort(List<PlanetMeta> entries){
        var ranks=new HashMap<String,Long>();var pins=new HashSet<String>();
        for(var p:entries){
            if(pinned(p.id))pins.add(p.id);
            ranks.put(p.id,mark(p.id,".time").toFile().lastModified());
        }
        entries.sort(Comparator.comparing((PlanetMeta p)->!pins.contains(p.id))
            .thenComparing(Comparator.comparingLong((PlanetMeta p)->ranks.get(p.id)).reversed())
            .thenComparing(p->p.name,String.CASE_INSENSITIVE_ORDER));
    }
    Path target(String id)throws IOException{
        Path d=paths.get(id);
        if(d==null||!pending(id)||!Files.isRegularFile(d.getParent().resolve("level.dat"),NOFOLLOW_LINKS)
            ||!Files.isDirectory(d.getParent(),NOFOLLOW_LINKS))throw new IOException("Save unavailable or already mapped. Refresh the list.");
        return d;
    }
    static void compact(Path dir)throws Exception{
        Path db=dir.resolve("db");
        long expected;
        try(var c=DriverManager.getConnection(GeoDb.url(db)+";IFEXISTS=TRUE","sa","");var s=c.createStatement()){
            try(var rows=s.executeQuery("SELECT v FROM meta WHERE k='dataVersion'")){expected=rows.next()?rows.getLong(1):0;}
            s.execute("SHUTDOWN COMPACT");
        }
        MinecraftRecovery.verify(db,expected,true);
    }
    void migrate(PlanetManager pm,String source,String destination)throws Exception{
        Path to=target(destination),from=pm.dir(source);
        if(paths.containsKey(source)||!pm.get(source).minecraft()||!Files.isDirectory(from,NOFOLLOW_LINKS))
            throw new IOException("Choose a standalone Minecraft map.");
        Path region=MinecraftAnvil.regions(to.getParent()).toRealPath();
        verifySource(from,region);
        if(!Files.getFileStore(from).equals(Files.getFileStore(to.getParent())))
            throw new IOException("Moving a map requires both folders on the same drive.");
        Path snapshot=pm.backup(source,"before-migration");
        Path rescue=Files.createDirectories(prefs.resolveSibling("migration-backups").resolve(source));
        Files.copy(snapshot,rescue.resolve(snapshot.getFileName()));
        verifySource(from,region);
        Files.writeString(from.resolve(".rescan-after-move"),"1");
        Files.move(from,target(destination),StandardCopyOption.ATOMIC_MOVE);
        if(pinned(source)&&!pinned(destination))pin(destination);
    }
    static void verifySource(Path from,Path region)throws Exception{
        MinecraftRecovery.verify(from.resolve("db"),-1,true);
        try(var c=DriverManager.getConnection(GeoDb.url(from.resolve("db"))+";IFEXISTS=TRUE;ACCESS_MODE_DATA=r","sa","");
            var s=c.createStatement();var rows=s.executeQuery("SELECT v FROM meta WHERE k='mc.source'")){
            if(rows.next()&&!Path.of(rows.getString(1)).toAbsolutePath().normalize().equals(region))
                throw new IOException("The recorded Minecraft save differs from your selection. No map moved.");
        }
    }
    void refreshMoved(PlanetManager pm,PlanetMeta p)throws Exception{
        Path d=pm.dir(p.id),marker=d.resolve(".rescan-after-move");
        if(!paths.containsKey(p.id)||!Files.isRegularFile(marker,NOFOLLOW_LINKS))return;
        Path region=MinecraftAnvil.regions(d.getParent());
        MinecraftScan.Bounds bounds;
        try(var db=new GeoDb(d.resolve("db"))){bounds=MinecraftScan.Bounds.load(db);}
        var report=MinecraftScan.run(d,p,new MinecraftScan.Plan(region,bounds),()->false,s->{});
        if(report.scanned()==0)throw new IOException("The save could not be surveyed. "+report.firstError());
        Files.delete(marker);
    }
    synchronized void initialise(PlanetManager pm,PlanetMeta p)throws Exception{
        Path to=target(p.id),save=to.getParent(),region=MinecraftAnvil.regions(save);
        Path stage=Files.createTempDirectory(save,".realms-import-");
        try{
            p.port=pm.freePort();p.shoreBackup=true;p.zoom=16;p.autoLogin=true;
            p.created=System.currentTimeMillis()/1000;p.seed=new Random().nextLong();
            for(String sub:List.of("db","tilecache","logs","backups"))Files.createDirectories(stage.resolve(sub));
            p.save(stage);
            try(var db=new GeoDb(stage.resolve("db"))){
                new Accounts(db).create("admin",UUID.randomUUID().toString(),"admin");
            }
            var report=MinecraftScan.run(stage,p,new MinecraftScan.Plan(region,MinecraftScan.Bounds.ALL),()->false,x->{});
            if(report.scanned()==0)throw new IOException("No readable chunks yet. "+report.firstError());
            Files.move(stage,target(p.id),StandardCopyOption.ATOMIC_MOVE);
        }finally{if(Files.exists(stage))PlanetManager.deleteTree(stage);}
    }
}
