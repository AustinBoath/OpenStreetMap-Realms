package realms;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import static realms.MinecraftTest.check;

final class BridgeUpdateTest {
    private static void expectPause(PlanetMeta meta,Path planet,boolean retry)throws Exception{
        var runtime=new PlanetRuntime(meta,planet);
        try{runtime.start();runtime.close();throw new AssertionError("Started with an incompatible bridge");}
        catch(BridgeUpdate.Pause paused){check(paused.retry==retry);}
    }
    private static void fixture(Path file,String version)throws IOException{
        try(var jar=new JarOutputStream(Files.newOutputStream(file))){
            jar.putNextEntry(new JarEntry("fabric.mod.json"));
            jar.write(Json.compact(Map.of("id","realms_bridge","version",version)).getBytes());
            jar.closeEntry();
        }
    }
    static void test(PlanetMeta meta,Path planet,Path day,Path game)throws Exception{
        check(BridgeUpdate.check(planet)==null);
        Path link=planet.resolve("journeymap.path");
        Files.writeString(link,day.toString());
        Path signal=day.resolveSibling("realms-water/bridge.live");
        Path mods=game.resolve("mods"),jar=mods.resolve(MinecraftWorld.MOD);
        Path renamed=mods.resolve("download (2).jar");
        Files.move(jar,renamed);
        fixture(renamed,"1.3.0");
        byte[] old=Files.readAllBytes(renamed);
        Files.writeString(signal,"realms-26.2-v1");
        expectPause(meta,planet,true);
        try(var in=BridgeUpdate.class.getResourceAsStream("/"+MinecraftWorld.MOD)){
            check(Arrays.equals(in.readAllBytes(),Files.readAllBytes(renamed)));
        }
        try(var backups=Files.newDirectoryStream(mods,"*.bak")){
            check(Arrays.equals(old,Files.readAllBytes(backups.iterator().next())));
        }
        check(!Files.exists(jar));
        expectPause(meta,planet,true);
        Files.delete(signal);
        expectPause(meta,planet,true);
        Files.writeString(signal,BridgeUpdate.SIGNAL);
        check(BridgeUpdate.check(planet).equals(day));
        Files.delete(signal);
        check(BridgeUpdate.check(planet).equals(day));
        fixture(jar,"1.1.0");
        expectPause(meta,planet,false);
        Files.delete(renamed);
        fixture(jar,"9.0.0");
        expectPause(meta,planet,false);
        Files.writeString(jar,"unrelated");
        expectPause(meta,planet,false);
        check(Files.readString(jar).equals("unrelated"));
        Files.delete(jar);
        expectPause(meta,planet,true);
        check(Files.isRegularFile(jar));
        Files.writeString(signal,BridgeUpdate.SIGNAL);
        check(BridgeUpdate.check(planet).equals(day));
        Files.delete(signal);
        Files.delete(link);
    }
}
