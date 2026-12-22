package realms;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.Base64;
import javax.imageio.ImageIO;

public class WebsiteLogoTest {
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("logo-test");
        try{
            PlanetManager pm=new PlanetManager(root);
            PlanetMeta p=pm.create("Kingsley & Co","SANDBOX","admin","1234");
            if(!p.websiteLogo.isEmpty())throw new AssertionError();
            Path source=root.resolve("logo.png");
            var image=new BufferedImage(1200,200,BufferedImage.TYPE_INT_ARGB);
            var g=image.createGraphics();
            g.setColor(java.awt.Color.RED);g.fillRect(300,0,600,200);g.dispose();
            ImageIO.write(image,"png",source.toFile());
            String encoded=WebsiteLogo.encode(source);
            if(Files.exists(Dirs.web().resolve("ogf/index.html"))){
                if(Pages.viewer(p,null).contains("MinecraftStreetMap.png"))throw new AssertionError("Unexpected sandbox logo");
                PlanetMeta mc=new PlanetMeta();mc.name="Overworld";mc.type="MINECRAFT";
                if(!Pages.viewer(mc,null).contains("MinecraftStreetMap.png"))throw new AssertionError("No Minecraft default");
                if(ImageIO.read(Dirs.web().resolve("ogf/images/MinecraftStreetMap.png").toFile())==null)throw new AssertionError("Missing artwork");
                mc.websiteLogo=encoded;
                if(Pages.viewer(mc,null).contains("MinecraftStreetMap.png"))throw new AssertionError("Custom logo replaced");
            }
            var output=ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(encoded)));
            if(output.getWidth()!=408||output.getHeight()!=68||output.getRGB(0,0)!=0||output.getRGB(200,30)!=0xffff0000)
                throw new AssertionError("Logo size or transparency changed");
            p.websiteLogo=encoded;p.save(pm.dir(p.id));
            Files.delete(source);
            Path backup=pm.backup(p.id,"branded");
            PlanetMeta copy=pm.duplicate(p.id);
            if(!copy.websiteLogo.equals(encoded))throw new AssertionError("Copy lost logo");
            p.websiteLogo="";p.save(pm.dir(p.id));
            if(!pm.get(p.id).websiteLogo.isEmpty())throw new AssertionError("Reset failed");
            pm.restore(p.id,backup);
            if(!pm.get(p.id).websiteLogo.equals(encoded))throw new AssertionError("Restore failed");
            var renamed=pm.rename(p.id,"Riverina");
            if(!renamed.websiteLogo.equals(encoded))throw new AssertionError("Rename lost logo");
            Files.writeString(source,"<svg/>");
            try{WebsiteLogo.encode(source);throw new AssertionError("Accepted non-raster file");}
            catch(IOException expected){}
            System.out.println("Website branding tests passed");
        }finally{PlanetManager.deleteTree(root);}
    }
}
