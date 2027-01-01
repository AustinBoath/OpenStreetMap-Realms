package realms;

import java.nio.file.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;
import static realms.MinecraftWorld.*;

public class MinecraftTest {
    static void check(boolean result){if(!result)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("minecraft-test");
        try {
            MinecraftPlacesTest.test(root.resolve("places"));
            MinecraftCoastTest.test(root.resolve("coast"));
            MinecraftScanTest.test(root.resolve("scan"));
            var pm=new PlanetManager(root);
            var meta=pm.create("Overworld","MINECRAFT","admin","1234");
            Path game=Files.createDirectories(root.resolve("instance"));
            Path linked=Files.createDirectories(game.resolve("journeymap/data/sp/My Town/overworld/day"));
            Path day=game.resolve("journeymap/data/sp/Offline/overworld/day");
            Files.createDirectories(linked.getParent().getParent().resolve("the_nether/day"));
            check(MinecraftSetup.maps(game).equals(java.util.List.of(linked)));
            check(MinecraftSetup.pulse(linked)==0);
            Path signal=Files.createDirectories(linked.resolveSibling("realms-water")).resolve("bridge.live");
            Files.writeString(signal,"realms-26.2-v1");
            check(MinecraftSetup.pulse(linked)>0 && MinecraftSetup.pulse(day)==0);
            Files.setLastModifiedTime(signal,java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()-16000));
            check(MinecraftSetup.pulse(linked)==0);
            if(MinecraftTest.class.getResource("/"+MOD)!=null){
                MinecraftSetup.install(game,false);
                try(var mod=new java.util.jar.JarFile(game.resolve("mods").resolve(MOD).toFile())){
                    check(mod.getEntry("realms/bridge/RealmsBridge.class")!=null);
                }
                try{ MinecraftSetup.install(game,false);throw new AssertionError(); }
                catch(FileAlreadyExistsException expected){}
                MinecraftSetup.install(game,true);
                BridgeUpdateTest.test(meta,pm.dir(meta.id),linked,game);
            }
            Files.createDirectories(day);
            Path samples=Files.createDirectories(day.resolveSibling("realms-water"));
            var image=new BufferedImage(512,512,BufferedImage.TYPE_INT_ARGB);
            image.setRGB(511,0,0xff117733);
            ImageIO.write(image,"png",day.resolve("-1,0.png").toFile());
            link(pm.dir(meta.id),meta,day);
            check(pm.get(meta.id).minecraft() && meta.zoom==16);
            byte[] a=new byte[256];
            a[15]=3;
            for(int i=32;i<80;i++)a[i]=2;
            a[49]=0;
            Files.write(samples.resolve("-1,0.bin"),a);
            try(var db=new GeoDb(pm.dir(meta.id).resolve("db"));var world=new MinecraftWorld(day,db,1)){
                world.sync();
                var tile=ImageIO.read(new ByteArrayInputStream(world.tile(19,262143,262144)));
                check(tile.getRGB(255,0)==0xff117733 && tile.getRGB(251,0)==0xffaad3df);
                Files.write(samples.resolve("0,0.bin"),new byte[256]);
                world.sync();
                long version=db.dataVersion.get();
                world.sync();check(db.dataVersion.get()==version);
                var map=db.map(-.001,-.001,.001,.001);
                double surface=0;
                int coast=0;
                for(var e:map){
                    check(!"water".equals(e.tags.get("natural")));
                    if(!"coastline".equals(e.tags.get("natural")))continue;
                    coast++;
                    double area=0;
                    for(int i=1;i<e.nodes.length;i++){
                        var p=db.get('n',e.nodes[i-1]);var q=db.get('n',e.nodes[i]);
                        area+=Math.round(p.lon/1e7/lon(1))*(Math.round(q.lat/1e7/lat(1))-Math.round(p.lat/1e7/lat(1)));
                    }
                    surface-=area;
                }
                check(coast>=2 && surface==464);
                byte[] west=new byte[256],east=new byte[256];
                for(int i=0;i<11;i++){
                    for(int k=0;k<7;k++){
                        int col=10+i;
                        (col<16?west:east)[k*16+(col%16)]=(byte)(k==3 && i%3==0?6:5);
                    }
                }
                west[15*16]=5;
                for(int i=0;i<10;i++)west[12*16+i]=5;
                for(int i=0;i<6;i++)west[9*16+i]=4;
                Files.write(samples.resolve("1,0.bin"),west);
                world.sync();
                check(db.map(-.001,-.001,.001,.001).stream().noneMatch(e->"paved".equals(e.tags.get("surface"))));
                Files.write(samples.resolve("2,0.bin"),east);
                world.sync();
                var roads=db.map(-.001,-.001,.001,.001);
                check(roads.stream().filter(e->"paved".equals(e.tags.get("surface"))).count()==1);
                check(roads.stream().filter(e->"gravel".equals(e.tags.get("surface"))).count()==1);
                var road=roads.stream().filter(e->"paved".equals(e.tags.get("surface"))).findFirst().orElseThrow();
                check(road.nodes.length==2);
                check(db.get('n',road.nodes[0]).lat==Math.round(lat(3.5)*1e7));
                check(db.get('n',road.nodes[1]).lon==Math.round(lon(36.5)*1e7));
                west[12*16+10]=5;
                Files.write(Files.createDirectories(samples.resolve("ramps")).resolve("1,0.bin"),west);
                world.sync();
                check(db.map(-.001,-.001,.001,.001).stream().filter(e->"paved".equals(e.tags.get("surface"))).count()==2);
                version=db.dataVersion.get();
                try(var again=new MinecraftWorld(day,db,1)){
                    again.sync();check(db.dataVersion.get()==version);
                }
            }
            var file=root.resolve("news");
            check(ReleaseNotes.due(file,"1"));
            Files.writeString(file,"1");
            check(!ReleaseNotes.due(file,"1") && ReleaseNotes.due(file,"2"));
            int[] count={0};
            for(String build:java.util.List.of("1","2","2","3","3"))
                ReleaseNotes.once(file,build,()->count[0]++);
            check(count[0]==2 && Files.readString(file).equals("3"));
            javax.swing.SwingUtilities.invokeAndWait(()->check(ReleaseNotes.card().getPreferredSize().height>200));
            check(Pages.editor(meta).contains("background=journeymap"));
            check(!Pages.editor(new PlanetMeta()).contains("journeymap"));
            if(args.length>0){
                meta.port=21937;
                try(var rt=new PlanetRuntime(meta,pm.dir(meta.id))){
                    rt.start();
                    System.out.println(rt.url());
                    Thread.sleep(600000);
                }
            }
            System.out.println("Minecraft tests passed");
        }finally{PlanetManager.deleteTree(root);}
    }
}
