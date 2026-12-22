package realms;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static realms.MinecraftWorld.MOD;

/** Check the linked instance before opening any database or binding the planet's port. */
final class BridgeUpdate {
    static final String VERSION="1.3.0", SIGNAL="realms-26.2-v1/"+VERSION;
    static class Pause extends IOException {
        final boolean retry;
        Pause(String message,boolean retry){super(message);this.retry=retry;}
    }
    private static Pause restart(String reason){
        return new Pause(reason+"\n\nRelaunch Minecraft 26.2 with Fabric and enter this Overworld.\nThen choose Check again to start the map.",true);
    }
    static Path instance(Path day)throws IOException{
        Path real=day.toRealPath();
        for(Path p=real.getParent();p!=null;p=p.getParent()){
            if(p.endsWith("journeymap/data") && p.getParent().getParent()!=null && real.endsWith("day")
                && p.relativize(real).getNameCount()>=4)return p.getParent().getParent();
        }
        throw new Pause("Choose a JourneyMap day folder under your instance’s journeymap/data folder.\nRealms could not identify the game folder safely.",false);
    }
    record Installed(Path file,String version){}
    private static String version(Path jar)throws IOException{
        try(var file=new JarFile(jar.toFile(),false)){
            var entry=file.getJarEntry("fabric.mod.json");
            if(entry==null)return null;
            try(var in=file.getInputStream(entry)){
                byte[] data=in.readNBytes(262145);
                if(data.length>262144)return null;
                var info=Json.parseObject(new String(data,StandardCharsets.UTF_8));
                if(!"realms_bridge".equals(info.get("id")))return null;
                return String.valueOf(info.get("version"));
            }
        }catch(RuntimeException e){throw new IOException("Unreadable Fabric metadata",e);}
    }
    private static Installed find(Path mods)throws IOException{
        Installed found=null;
        if(Files.isSymbolicLink(mods))throw new Pause("The mods folder is a link. Update the bridge manually in "+mods,false);
        if(!Files.exists(mods,NOFOLLOW_LINKS))return null;
        try(var jars=Files.newDirectoryStream(mods,p->p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))){
            for(Path jar:jars){
                String name=jar.getFileName().toString();
                boolean expected=name.equalsIgnoreCase(MOD)||name.toLowerCase(Locale.ROOT).startsWith("realms-bridge");
                String v=null;
                if(Files.isRegularFile(jar))try{v=version(jar);}catch(IOException ignored){}
                if(v==null){
                    if(expected)throw new Pause("Unrecognised bridge file. Move it out of mods and retry.\n"+jar,false);
                    continue;
                }
                if(Files.isSymbolicLink(jar))throw new Pause("Update the linked companion manually.\n"+jar,false);
                if(found!=null)throw new Pause("Two Realms companions found. Keep only one in mods.\n"+found.file+"\n"+jar,false);
                found=new Installed(jar,v);
            }
        }
        return found;
    }
    private static int[] digits(String v){
        return Arrays.stream(v.split("[.]")).mapToInt(Integer::parseInt).toArray();
    }
    static synchronized Path check(Path planet)throws IOException{
        Path link=planet.resolve("journeymap.path");
        if(!Files.exists(link,NOFOLLOW_LINKS))return null; // Saved-world-only planet.
        Path day=Path.of(Files.readString(link));
        if(!Files.isDirectory(day))throw new Pause("JourneyMap folder unavailable. Reconnect the game folder and try again.\n"+day,false);
        Path game=instance(day),mods=game.resolve("mods"),pending=mods.resolve(".realms-relaunch");
        Installed old=find(mods);
        if(Files.exists(pending,NOFOLLOW_LINKS)&&!Files.isRegularFile(pending,NOFOLLOW_LINKS))
            throw new Pause("Unexpected restart marker in "+mods,false);
        if(old==null || !VERSION.equals(old.version)){
            if(old!=null && (!old.version.matches("[0-9]{1,6}([.][0-9]{1,6}){2}") ||
                Arrays.compare(digits(old.version),digits(VERSION))>=0))
                throw new Pause("Found bridge "+old.version+". Update Realms or install bridge "+VERSION+" manually.\n"+old.file,false);
            try{
                Files.createDirectories(mods);
                Path target=old==null?mods.resolve(MOD):old.file;
                Path tmp=Files.createTempFile(mods,"realms-",".part");
                try(var in=BridgeUpdate.class.getResourceAsStream("/"+MOD)){
                    if(in==null)throw new Pause("The bundled bridge is missing. Reinstall OpenStreetMap Realms.",false);
                    Files.copy(in,tmp,StandardCopyOption.REPLACE_EXISTING);
                    if(!VERSION.equals(version(tmp)))throw new Pause("Bridge version mismatch in desktop package. Reinstall Realms.",false);
                    if(old!=null){
                        Path backup=Files.createTempFile(mods,"realms-"+old.version+"-",".bak");
                        Files.copy(target,backup,StandardCopyOption.REPLACE_EXISTING);
                    }
                    if(!Files.exists(pending,NOFOLLOW_LINKS))Files.createFile(pending);
                    else Files.setLastModifiedTime(pending,java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
                    if(old==null)Files.move(tmp,target);
                    else Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                }finally{Files.deleteIfExists(tmp);}
            }catch(Pause e){throw e;}
            catch(IOException e){throw new Pause("Bridge update failed. Close Minecraft completely, check folder permissions and retry.\n"+e.getMessage(),true);}
            throw restart(old==null?"Installed Realms Bridge "+VERSION+".":"Updated Realms Bridge from "+old.version+" to "+VERSION+".");
        }
        String live=MinecraftSetup.live(day);
        if(!live.isEmpty()&&!SIGNAL.equals(live))throw restart("Minecraft is still running a different bridge version.");
        if(Files.exists(pending,NOFOLLOW_LINKS)){
            if(!SIGNAL.equals(live)||MinecraftSetup.pulse(day)<Files.getLastModifiedTime(pending).toMillis())throw restart("Waiting for Realms Bridge "+VERSION+" to connect.");
            Files.delete(pending);
        }
        return day;
    }
}
