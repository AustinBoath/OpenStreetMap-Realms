package realms;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.*;
import javax.imageio.ImageIO;
import static realms.MinecraftTest.check;
import static realms.MinecraftWorld.*;

final class MinecraftCoastTest {
    static Chunk chunk(int x,int z,byte[] cells){return new Chunk(x+","+z+".bin",x,z,cells);}

    static void test(Path root)throws Exception{
        var pm=new PlanetManager(root);
        var meta=pm.create("Coast","MINECRAFT","admin","1234");
        var dir=pm.dir(meta.id);
        meta.shoreBackup=false;
        meta.save(dir);
        try(var db=new GeoDb(dir.resolve("db"))){
            db.bulkLoad(1,"Minecraft • JourneyMap surface survey",b->{
                try(var s=b.transaction().prepareStatement("INSERT INTO mc_chunks VALUES('0,0.bin',?)")){
                    byte[] cells=new byte[256];
                    for(int i=0;i<256;i++)if(i%16>=4 && i%16<12 && i/16>=4 && i/16<12)cells[i]=1;
                    cells[8*16+8]=0;
                    s.setBytes(1,cells);s.executeUpdate();
                }
                long a=b.node(0,0,Map.of()),d=b.node(0,100,Map.of()),e=b.node(100,100,Map.of());
                b.way(new long[]{a,d,e,a},new int[]{0,0,0,100,100,100,0,0},Map.of("source","Minecraft","natural","water","water","lake"));
                b.way(new long[]{a,d},new int[]{0,0,0,100},Map.of("highway","track"));
            });
            db.bulkLoad(1,"Hand drawn",b->{
                long a=b.node(100,0,Map.of()),d=b.node(200,100,Map.of());
                b.way(new long[]{a,d},new int[]{100,0,200,100},Map.of("source","Minecraft","natural","water","name","Manual"));
            });
        }
        var steps=new ArrayList<MinecraftUpgrade.Step>();
        check(MinecraftUpgrade.run(pm,meta.id,steps::add));
        check(steps.getFirst().message().contains("Backing up"));
        check(steps.stream().anyMatch(s->s.total()==1 && s.done()==1));
        check(!MinecraftUpgrade.run(pm,meta.id,steps::add));
        check(pm.backups(meta.id).size()==1);
        try(var db=new GeoDb(dir.resolve("db"))){
            MinecraftWater.upgrade(db,1);
            long v=db.dataVersion.get();
            MinecraftWater.upgrade(db,1);check(db.dataVersion.get()==v);
            byte[] sea=new byte[256];
            Arrays.fill(sea,(byte)3);
            check(MinecraftScan.importSaved(db,1,List.of(chunk(-1,0,sea)))==1);
            check(MinecraftScan.importSaved(db,1,List.of(chunk(-1,0,sea)))==0);
            check(db.dataVersion.get()==v);
            var map=db.map(-.001,-.001,.001,.001);
            check(map.stream().noneMatch(e->e.tags.containsKey("water")));
            check(map.stream().anyMatch(e->"Manual".equals(e.tags.get("name"))));
            check(map.stream().anyMatch(e->"track".equals(e.tags.get("highway"))));
            var rings=map.stream().filter(e->GeoDb.isCoast(e.tags)).toList();
            check(rings.size()==3);
            for(var ring:rings)check(ring.nodes.length==5 && ring.nodes[0]==ring.nodes[4]);
            var renderer=new TileRenderer(db,meta);
            var tile=ImageIO.read(new ByteArrayInputStream(renderer.render(19,262144,262144)));
            check(tile.getRGB(8,8)==0xfff2efe9 && tile.getRGB(20,20)==0xffaad3df);
            check(tile.getRGB(28,28)==0xfff2efe9 && tile.getRGB(80,10)==0xffaad3df);
            MinecraftScan.importSaved(db,1,List.of(chunk(1,0,new byte[256])));
            tile=ImageIO.read(new ByteArrayInputStream(renderer.render(19,262144,262144)));
            check(tile.getRGB(80,10)==0xfff2efe9);
            var next=db.map(-.001,-.001,.001,.001);
            check(next.stream().filter(e->GeoDb.isCoast(e.tags)).count()==3);
            check(rings.stream().filter(a->next.stream().anyMatch(e->e.type=='w' && e.id==a.id)).count()==2);
            // A one-block comb exceeds the API way limit. Every split must share its end node.
            var comb=new ArrayList<Chunk>();
            for(int x=0;x<6;x++)for(int z=0;z<6;z++){
                byte[] cells=new byte[256];
                for(int i=0;i<256;i++){
                    int row=(i/16)%4,col=x*16+i%16;
                    if(col>0 && row!=0 && !(row==1 && col%2==0))cells[i]=2;
                }
                comb.add(chunk(4+x,4+z,cells));
            }
            MinecraftScan.importSaved(db,1,comb);
            var balance=new HashMap<Long,Integer>();
            int parts=0;
            for(var e:db.map(.0005,-.002,.002,-.0005))if(GeoDb.isCoast(e.tags)){
                check(e.nodes.length<=GeoDb.MAX_WAY_NODES);
                balance.merge(e.nodes[0],1,Integer::sum);
                balance.merge(e.nodes[e.nodes.length-1],-1,Integer::sum);
                parts++;
            }
            check(parts>=2 && balance.values().stream().allMatch(n->n==0));
        }
    }
}
