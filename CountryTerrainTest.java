package realms;

import java.nio.file.*;
import java.util.*;

public class CountryTerrainTest {
    public static void main(String[] args)throws Exception{
        for(int seed=0;seed<80;seed++){
            double area=seed%2==0?268000:10;
            CountryTerrain t=new CountryTerrain(seed,area,seed%3*65-65,seed%4);
            var coast=new HashSet<>(t.coast);
            if(coast.size()!=t.coast.size()||Math.abs(CountryTerrain.signedArea(t.coast)*t.km*t.km-area)>.001)
                throw new AssertionError("Coast "+seed);
            for(int i=0;i<t.M;i++) if(t.z[i]>0){
                int j=t.drain[i];
                if(t.z[j]>=t.z[i]||t.z[j]<=0&&!coast.contains(t.edge(i,j,t.z)))
                    throw new AssertionError("Outlet "+seed+" "+i);
            }
            if(args.length>0&&seed<8) javax.imageio.ImageIO.write(t.preview(),"png",Path.of(args[0],seed+".png").toFile());
        }
        PlanetManager pm=new PlanetManager(Files.createTempDirectory("country-test"));
        PlanetMeta p=pm.create("Country","RANDOM_COUNTRY_42000_-35_2_-123","boss","secret1");
        if(p.seed!=-123||p.lat!=-35||p.lon!=0) throw new AssertionError("Settings");
        try(GeoDb db=new GeoDb(pm.dir(p.id).resolve("db"))){
            if(db.wayIndex().size()<3) throw new AssertionError("Missing ways");
            System.out.println("Passed 80 terrains and database import, "+db.wayIndex().size()+" ways");
        }
    }
}
