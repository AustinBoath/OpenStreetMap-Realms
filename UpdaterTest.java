package realms;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

public class UpdaterTest {
    static byte[] archive(String extra,boolean missing)throws Exception{
        var bytes=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(bytes)){
            var files=new ArrayList<>(List.of("runtime/bin/javaw.exe","lib/h2.jar","lib/realms-1.3.0.jar",
                "web/id/iD.min.js","web/leaflet/leaflet.js","carto/project.xml","carto/renderer/worker.py",
                "native/pg/bin/postgres.exe","native/pg/bin/initdb.exe","native/pg/bin/pg_ctl.exe",
                "native/pg/lib/postgis-3.dll","native/osm/osm2pgsql.exe","native/mapnik/realms-mapnik.exe",
                "native/mapnik/proj.db","native/fonts/NotoSans-Regular.ttf","build-number.txt"));
            if(missing)files.remove("lib/h2.jar");
            if(extra!=null)files.add(extra);
            for(String name:files){
                zip.putNextEntry(new ZipEntry("OpenStreetMap-Realms/"+name));
                if(name.equals("lib/realms-1.3.0.jar")){
                    var jar=new ZipOutputStream(zip);
                    jar.putNextEntry(new ZipEntry("realms/Main.class"));jar.write(1);jar.finish();
                }else zip.write("23".getBytes());
            }
        }
        return bytes.toByteArray();
    }
    static Updater.Release release(byte[] bytes)throws Exception{
        return new Updater.Release(23,bytes.length,"sha256:"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
    }
    static void reject(Path root,byte[] data,Updater.Release release)throws Exception{
        try{
            Updater.install(root,release,new ByteArrayInputStream(data),s->{});
            throw new AssertionError("Invalid package was installed");
        }catch(IOException expected){}
        try(var list=Files.list(root.resolve("realms-updates"))){
            if(list.findAny().isPresent())throw new AssertionError("Incomplete update left behind");
        }
    }
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("Realms test ");
        try{
            Files.writeString(root.resolve("build-number.txt"),"22");
            byte[] data=archive(null,false);
            byte[] damaged=data.clone();damaged[50]^=1;
            reject(root,damaged,release(data));
            reject(root,Arrays.copyOf(data,60),release(data));
            for(byte[] wrong:List.of(archive("../escape",false),archive(null,true)))reject(root,wrong,release(wrong));
            var good=release(data);
            String releases=Json.compact(List.of(Map.of("tag_name","desktop-dev-23","assets",List.of(
                Map.of("name",Updater.PACKAGE,"size",good.size(),"digest",good.digest(),"state","uploaded")))));
            if(!Updater.latest(releases).equals(good))throw new AssertionError("Release selection failed");
            Updater.install(root,good,new ByteArrayInputStream(data),System.out::println);
            if(Updater.build(root)!=22||Updater.build(root.resolve("realms-updates/23"))!=23)throw new AssertionError("Incorrect build");
            System.out.println("In-app installation and rejection tests passed");
        }finally{PlanetManager.deleteTree(root);}
    }
}
