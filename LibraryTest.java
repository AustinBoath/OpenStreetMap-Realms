package realms;
import java.nio.file.*;
import java.util.*;
import static realms.MinecraftTest.check;
import static realms.MinecraftWorld.*;

final class LibraryTest {
    static Path save(Path saves,String name)throws Exception{
        Path path=Files.createDirectories(saves.resolve(name));
        Files.writeString(path.resolve("level.dat"),"unchanged");
        MinecraftScanTest.fixture(Files.createDirectories(path.resolve("region")),0);
        return path;
    }
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("realms-library-test");
        try{
            Path saves=root.resolve("saves"),a=save(saves,"One"),b=save(saves,"Two");
            Files.createDirectories(saves.resolve("Not a world"));
            var pm=new PlanetManager(root.resolve("planets"),saves);
            var list=pm.list();check(list.size()==2);
            var one=list.getFirst();var two=list.getLast();
            check(pm.worlds.pending(one.id)&&Files.notExists(pm.dir(one.id)));
            pm.worlds.opened(two.id);check(pm.list().getFirst().id.equals(two.id));
            pm.worlds.pin(one.id);check(pm.list().getFirst().id.equals(one.id));
            pm.worlds.pin(one.id);check(pm.list().getFirst().id.equals(two.id));
            pm.worlds.initialise(pm,one);
            check(pm.get(one.id).id.equals(one.id)&&pm.worlds.pending(two.id));
            check(Files.readString(a.resolve("level.dat")).equals("unchanged"));
            var standalone=pm.create("Existing","MINECRAFT","admin","1234");
            Path src=pm.dir(standalone.id);
            MinecraftScan.run(src,standalone,new MinecraftScan.Plan(b.resolve("region"),MinecraftScan.Bounds.ALL),()->false,s->{});
            var wrong=save(saves,"Wrong");
            pm.list();try{pm.worlds.migrate(pm,standalone.id,WorldLibrary.key("Wrong"));throw new AssertionError();}
            catch(java.io.IOException expected){check(Files.exists(src)&&Files.notExists(wrong.resolve(WorldLibrary.FOLDER)));}
            pm.worlds.migrate(pm,standalone.id,two.id);
            check(!Files.exists(src)&&pm.backups(two.id).size()==1);
            check(Files.isRegularFile(root.resolve("migration-backups").resolve(standalone.id).resolve(pm.backups(two.id).getFirst().getFileName())));
            check(pm.get(two.id).name.equals("Existing"));
            pm.worlds.refreshMoved(pm,pm.get(two.id));
            check(!Files.exists(pm.dir(two.id).resolve(".rescan-after-move")));
            check(Files.readString(b.resolve("level.dat")).equals("unchanged"));
            WorldLibrary.compact(pm.dir(two.id));
            System.out.println("Discovery, deferred scan, pinning, recency, migration, source rejection and compression passed");
            try(var db=new GeoDb(pm.dir(two.id).resolve("db"))){
                var cells=new byte[256];
                for(int i=0;i<16;i++){cells[i*16+8]=4;cells[8*16+i]=4;}
                MinecraftScan.importSaved(db,1,List.of(new Chunk("3,3.bin",3,3,cells)));
                List<Elem> ways=db.map(.00042,-.0006,.0006,-.00042).stream().filter(e->e.type=='w'&&"track".equals(e.tags.get("highway"))).toList();
                check(ways.size()==4);
                var counts=new HashMap<Long,Integer>();
                for(var way:ways)for(long node:way.nodes)counts.merge(node,1,Integer::sum);
                check(counts.containsValue(4));
                var e=ways.getFirst();
                check(db.history('w',e.id).size()==1);
                long cs=db.createChangeset(1,Map.of("comment","test"));
                StringBuilder xml=new StringBuilder("<osmChange><modify><way id='"+e.id+"' version='1' changeset='"+cs+"'>");
                for(long n:e.nodes)xml.append("<nd ref='"+n+"'/>");
                db.upload(cs,1,xml+"<tag k='name' v='Edited'/><tag k='highway' v='track'/></way></modify></osmChange>");
                check(db.history('w',e.id).size()==2);
                Arrays.fill(cells,(byte)0);
                for(int i=0;i<16;i++){cells[4*16+i]=4;cells[12*16+i]=4;}
                for(int x=0;x<5;x++)for(int z=6;z<=10;z++)cells[z*16+x]=7;
                for(int x=9;x<14;x++)for(int z=6;z<=10;z++)cells[z*16+x]=8;
                MinecraftScan.importSaved(db,1,List.of(new Chunk("6,6.bin",6,6,cells)));
                var map=db.map(.00082,-.0011,.0011,-.00082);
                var split=map.stream().filter(w->w.tags.containsKey("highway")).toList();
                check(split.size()==2&&Arrays.stream(split.getFirst().nodes).noneMatch(x->Arrays.stream(split.getLast().nodes).anyMatch(y->x==y)));
                check(map.stream().anyMatch(w->"beach".equals(w.tags.get("natural"))));
                check(map.stream().anyMatch(w->"yes".equals(w.tags.get("building"))));
                check(db.get('w',e.id).tags.get("name").equals("Edited"));
                System.out.println("Shared junction, separate roads, history, edits, beach and roof tests passed");
            }
        }finally{PlanetManager.deleteTree(root);}
    }
}
