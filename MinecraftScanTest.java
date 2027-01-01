package realms;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.ImageIO;
import static realms.MinecraftTest.check;
import static realms.MinecraftScan.*;

final class MinecraftScanTest {
    // One rising road, with alternate slabs and a buried parallel strip.
    static Path fixture(Path folder,int cx)throws Exception{
        var payload=new ByteArrayOutputStream();
        try(var d=new DataOutputStream(cx<0?new DeflaterOutputStream(payload):new net.jpountz.lz4.LZ4BlockOutputStream(payload))){
            d.writeByte(10);d.writeUTF("");
            d.writeByte(3);d.writeUTF("xPos");d.writeInt(cx);
            d.writeByte(3);d.writeUTF("zPos");d.writeInt(0);
            d.writeByte(8);d.writeUTF("Status");d.writeUTF("minecraft:full");
            d.writeByte(9);d.writeUTF("sections");d.writeByte(10);d.writeInt(1);
            d.writeByte(1);d.writeUTF("Y");d.writeByte(4);
            d.writeByte(10);d.writeUTF("block_states");
            d.writeByte(9);d.writeUTF("palette");d.writeByte(10);d.writeInt(4);
            for(String name:List.of("air","deepslate","cobbled_deepslate_slab","grass_block")){
                d.writeByte(8);d.writeUTF("Name");d.writeUTF("minecraft:"+name);d.writeByte(0);
            }
            long[] words=new long[256];
            for(int x=0;x<16;x++){
                for(int row=2;row<5;row++)words[((cx+1)*8+x/2)*16+row]|=(1L+x%2)<<(4*x);
                words[10]|=1L<<(4*x);
                words[26]|=3L<<(4*x);
            }
            d.writeByte(12);d.writeUTF("data");d.writeInt(words.length);
            for(long w:words)d.writeLong(w);
            d.writeByte(0);d.writeByte(0);d.writeByte(0);
        }
        Path path=folder.resolve("r."+cx+".0.mca");
        try(var f=new RandomAccessFile(path.toFile(),"rw")){
            f.setLength(12288);f.seek((cx&31)*4);f.writeInt(513);
            f.seek(8192);f.writeInt(payload.size()+1);f.writeByte(cx<0?2:4);f.write(payload.toByteArray());
        }
        return path;
    }
    static void test(Path root)throws Exception{
        var pm=new PlanetManager(root);
        var meta=pm.create("Survey","MINECRAFT","admin","1234");
        var planet=pm.dir(meta.id);
        Path folder=Files.createDirectories(root.resolve("dimensions/minecraft/overworld/region"));
        check(MinecraftAnvil.regions(root).equals(folder));
        var original=fixture(folder,-1);fixture(folder,0);
        byte[] before=Files.readAllBytes(original);
        var box=new Bounds(0,0,5000,5000);
        check(box.intersects(-2500,0,1)&&!box.intersects(2500,0,1));
        var result=run(planet,meta,new Plan(folder,box),()->false,v->{});
        if(result.scanned()!=2||result.added()!=2)throw new AssertionError(result);
        try(var db=new GeoDb(planet.resolve("db"))){
            check(Bounds.load(db).equals(box));
            var roads=db.map(-.001,-.001,.001,.001).stream().filter(e->"paved".equals(e.tags.get("surface"))).toList();
            // One continuous centreline crosses the two saved regions without a seam.
            check(roads.size()==1 && roads.getFirst().nodes.length==2);
            check(db.get('n',roads.getFirst().nodes[0]).lon<0&&db.get('n',roads.getFirst().nodes[1]).lon>0);
            var world=new MinecraftWorld(planet.resolve("survey"),db,1);
            world.survey=world.day;
            byte[] tile=new Bounds(0,0,16,16).ocean(world.tile(19,262144,262144),19,262144,262144);
            var image=ImageIO.read(new ByteArrayInputStream(tile));
            check(image.getRGB(5,10)==0xff434551 && image.getRGB(200,10)==0xffaad3df);
            world.close();
        }
        check(run(planet,meta,new Plan(folder,Bounds.ALL),()->false,v->{}).added()==0);
        check(Arrays.equals(before,Files.readAllBytes(original)));

        // A stale count in a 2.2.220 layout. The two set bits mark retired pages.
        String layout="chunk:1,block:2,len:1,pages:5,livePages:2,occupancy:03";
        try{new MinecraftStore().createChunk(layout);throw new AssertionError("Invalid count accepted");}
        catch(org.h2.mvstore.MVStoreException expected){check(MinecraftRecovery.damaged(expected));}
        String corrected=MinecraftStore.reconcile(layout);
        check(corrected.endsWith("livePages:3"));
        new MinecraftStore().createChunk(corrected);
        check(MinecraftStore.reconcile(corrected).equals(corrected));
        Path dbFile=planet.resolve("db/geo.mv.db");
        byte[] unchanged=Files.readAllBytes(dbFile);
        var recovered=MinecraftRecovery.recover(pm,meta.id,msg->{});
        check(recovered.chunks()==2 && !recovered.rollback());
        check(!meta.id.equals(recovered.planet().id) && meta.port!=recovered.planet().port);
        Path copy=pm.dir(recovered.planet().id);
        check(Files.isRegularFile(copy.resolve("survey/-1,0.png")));
        check(MinecraftRecovery.verify(copy.resolve("db"),-1,true)==2);
        check(Arrays.equals(unchanged,Files.readAllBytes(dbFile)));
        check(!pm.backup(meta.id,"before-minecraft-scan").equals(pm.backup(meta.id,"before-minecraft-scan")));
    }
}
