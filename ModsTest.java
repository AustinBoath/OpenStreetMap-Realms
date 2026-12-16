package realms;

import java.nio.file.*;
import java.util.zip.*;
import java.nio.charset.StandardCharsets;
import java.net.*;
import java.net.http.*;

public class ModsTest {
    static void reject(Path file)throws Exception{
        try{Mods.read(file);throw new AssertionError("Accepted invalid mod");}
        catch(IllegalArgumentException|java.io.IOException expected){}
    }
    public static void main(String[] args)throws Exception{
        Path home=Files.createTempDirectory("mods-test");
        System.setProperty("realms.home",home.toString());
        Path file=home.resolve("starter.realmsmod");
        Files.writeString(file,Mods.SAMPLE);
        var m=Mods.read(file);
        m.install();
        if(m.enabled()||!Mods.layers("test").equals("[]"))throw new AssertionError("Enabled on import");
        m.enable(true);
        if(!Mods.layers("test").contains("Survey point")||!Mods.header().equals(java.awt.Color.decode("#703E36")))throw new AssertionError();
        PlanetManager pm=new PlanetManager();
        var p=pm.create("Starter",m.country(),"admin","1234");
        if(p.seed!=987||p.lat!=-35)throw new AssertionError("Preset failed");
        try(var rt=new PlanetRuntime(p,pm.dir(p.id))){
            rt.start();
            var req=HttpRequest.newBuilder(URI.create(rt.url()+"/mods.json")).build();
            var client=HttpClient.newHttpClient();
            if(!client.send(req,HttpResponse.BodyHandlers.ofString()).body().contains("Survey point"))throw new AssertionError("Layer not served");
            m.enable(false);
            if(!client.send(req,HttpResponse.BodyHandlers.ofString()).body().equals("[]"))throw new AssertionError("Disable failed");
        }
        m.remove();
        if(!Mods.list().isEmpty()||pm.get(p.id).seed!=987)throw new AssertionError("Removal failed");
        Path zip=home.resolve("sample.zip");
        for(boolean extra:new boolean[]{false,true}){
            try(var stream=new ZipOutputStream(Files.newOutputStream(zip))){
                stream.putNextEntry(new ZipEntry("mod.json"));
                stream.write(Mods.SAMPLE.getBytes(StandardCharsets.UTF_8));
                if(extra)stream.putNextEntry(new ZipEntry("../unwanted"));
            }
            if(extra)reject(zip);else Mods.read(zip);
        }
        Files.writeString(file,Mods.SAMPLE.replace("my-sunrise","../bad"));reject(file);
        Files.writeString(file,Mods.SAMPLE.replace("Survey point","<script>"));reject(file);
        Files.writeString(file,Mods.SAMPLE.replace("[0, -35]","[200, -35]"));reject(file);
        System.out.println("Mod import, enable, world generation, HTTP layer, disable, removal and rejection tests passed.");
    }
}
