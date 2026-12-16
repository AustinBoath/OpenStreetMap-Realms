package realms;

import java.nio.file.*;
import java.util.*;
import java.io.*;
import javax.imageio.ImageIO;

/** Release gate. Use the distribution on disk and exercise the same Java bridge as the viewer. */
public class NativeCartoTest {
    static void sample(GeoDb db,long uid,String road)throws Exception{
        db.bulkLoad(uid,"Native test",b->{
            int[] ll={0,0,0,10000000,10000000,10000000,10000000,0,0,0};
            long[] nodes=new long[5];
            for(int i=0;i<4;i++)nodes[i]=b.node(ll[2*i],ll[2*i+1],Map.of());
            nodes[4]=nodes[0];
            b.way(nodes,ll,Map.of("natural","coastline"));
            b.way(new long[]{b.node(10000,1000,Map.of()),b.node(10000,100000,Map.of())},
                new int[]{10000,1000,10000,100000},Map.of("highway",road,"name","Test"));
        });
    }
    static byte[] tile(CartoRenderer r,int x,int y)throws Exception{
        for(int i=0;i<1200;i++){
            var tile=r.tile(17,x,y);
            if(tile.carto()){
                var im=ImageIO.read(new ByteArrayInputStream(tile.data()));
                if(im==null||im.getWidth()!=256||im.getHeight()!=256)throw new IOException("Bad PNG");
                return tile.data();
            }
            if(r.failed)throw new IOException(r.status);
            Thread.sleep(250);
        }
        throw new IOException("Native renderer timed out: "+r.status);
    }
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("Native test ");
        File log=root.resolve("carto.log").toFile();
        try(var db=new GeoDb(root.resolve("db"))){
            long uid=new Accounts(db).create("testuser","testpass","admin").id();
            sample(db,uid,"motorway");
            if(args.length>0){
                try(var engine=new NativeCarto(Dirs.web().resolveSibling("carto"),log)){
                    engine.start();engine.mirror(db,true);engine.mirror(db,false);
                }
                System.out.println("Bundled Windows PostgreSQL, hstore, PostGIS and osm2pgsql passed.");
                return;
            }
            PlanetMeta planet=new PlanetMeta();planet.type="ENDLESS_OCEAN";
            try(var r=new CartoRenderer(db,planet,root,()->{})){
                byte[] road=tile(r,65536,65535);
                byte[] sea=tile(r,65530,65535);
                byte[] land=tile(r,65544,65528);
                if(Arrays.equals(road,land)||Arrays.equals(land,sea))throw new IOException("Missing coastline or road");
                db.bulkLoad(uid,"Test live refresh",b->b.way(new long[]{b.node(21000,500,Map.of()),b.node(21000,50000,Map.of())},
                    new int[]{21000,500,21000,50000},Map.of("highway","primary")));
                if(Arrays.equals(road,tile(r,65536,65535)))throw new IOException("Map failed to refresh");
                System.out.println("Bundled Windows Mapnik rendered land, sea, motorway and changed road.");
            }
        }finally{
            if(log.exists())System.out.println(Files.readString(log.toPath(),java.nio.charset.StandardCharsets.ISO_8859_1));
            PlanetManager.deleteTree(root);
        }
    }
}
