package realms;

import java.nio.file.*;
import java.util.*;
import static realms.MinecraftTest.check;
import static realms.MinecraftWorld.*;

final class MinecraftPlacesTest {
    static int la(int z){return (int)Math.round(lat(z)*1e7);}
    static int lo(int x){return (int)Math.round(lon(x)*1e7);}
    static void square(GeoDb.Bulk b,int extent,String name,String level)throws Exception{
        int[] coords={la(-extent),lo(-extent),la(-extent),lo(extent),la(extent),lo(extent),
                      la(extent),lo(-extent),la(-extent),lo(-extent)};
        long[] ids=new long[5];
        for(int i=0;i<4;i++)ids[i]=b.node(coords[2*i],coords[2*i+1],Map.of());
        ids[4]=ids[0];
        b.way(ids,coords,level.isEmpty()?Map.of():Map.of("boundary","administrative","admin_level",level,"name",name));
    }
    static void test(Path root)throws Exception{
        var pm=new PlanetManager(root);
        var planet=pm.create("HUD","MINECRAFT","admin","1234");
        Path day=Files.createDirectories(root.resolve("journeymap/day"));
        Path file=day.resolveSibling("realms-water").resolve(LocationIndex.FILE);
        try(var db=new GeoDb(pm.dir(planet.id).resolve("db"));var world=new MinecraftWorld(day,db,1)){
            world.sync();
            check(LocationIndex.read(file).label(0,0).isEmpty());
            db.bulkLoad(1,"Places",b->{
                square(b,2000,"Deodeca","2");
                square(b,1000,"Riverina","4");
                square(b,100,"","");
                square(b,10,"","");
                b.node(la(0),lo(-500),Map.of("place","hamlet","name","Helma"));
                b.node(la(0),lo(10),Map.of("place","city","name","Kingsley"));
            });
            long cs=db.createChangeset(1,Map.of("comment","Add town"));
            db.upload(cs,1,"""
                <osmChange><create><relation changeset="%d" id="-1">
                <member type="way" ref="3" role="outer"/><member type="way" ref="4" role="inner"/>
                <tag k="name" v="Kingsley"/><tag k="type" v="boundary"/>
                <tag k="boundary" v="administrative"/><tag k="admin_level" v="8"/>
                </relation></create></osmChange>
                """.formatted(cs));
            world.sync();
            var index=LocationIndex.read(file);
            check(index.label(-50.5,20).equals("Kingsley, Riverina, Deodeca"));
            check(index.label(0,0).equals("Riverina, Deodeca"));
            check(index.label(-500,0).equals("Helma, Riverina, Deodeca"));
            check(index.label(-650,0).equals("Riverina, Deodeca"));
            check(index.label(1500,0).equals("Deodeca"));
            check(index.label(3000,0).isEmpty());
            db.bulkLoad(1,"New village",b->b.node(la(3000),lo(0),Map.of("place","village","name","Rivière")));
            world.sync();
            check(LocationIndex.read(file).label(0,3000).equals("Rivière"));
        }
        check(LocationIndex.read(file).label(50,25).equals("Kingsley, Riverina, Deodeca"));
    }
}
