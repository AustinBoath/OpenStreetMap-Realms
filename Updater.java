package realms;
import javax.swing.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
final class Updater {
 static void check(){
  if(!System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win"))return;
  Thread t=new Thread(()->{try{
   Path install=Path.of(System.getProperty("user.dir"));
   Path marker=install.resolve("build-number.txt");
   if(!Files.isRegularFile(marker))return;
   long current=Long.parseLong(Files.readString(marker).trim());
   HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build();
   var response=http.send(HttpRequest.newBuilder(URI.create("https://api.github.com/repos/AustinBoath/OpenStreetMap-Realms/releases?per_page=20")).timeout(Duration.ofSeconds(30)).build(),HttpResponse.BodyHandlers.ofString());
   if(response.statusCode()!=200)return;
   // Match release tags only; installer URL is constructed from a validated numeric build.
   var matcher=java.util.regex.Pattern.compile("\"tag_name\"\\s*:\\s*\"desktop-dev-([0-9]+)\"").matcher(response.body());
   long newest=current;while(matcher.find())newest=Math.max(newest,Long.parseLong(matcher.group(1)));
   if(newest<=current)return;
   final long build=newest;
   SwingUtilities.invokeLater(()->{
    if(JOptionPane.showConfirmDialog(null,"OpenStreetMap Realms update "+build+" is available. Download and install? Close any open planets before continuing.","Software update",JOptionPane.YES_NO_OPTION)!=JOptionPane.YES_OPTION)return;
    Thread download=new Thread(()->{try{
     Path file=Files.createTempDirectory("realms-update-").resolve("OpenStreetMap-Realms-Setup.exe");
     URI url=URI.create("https://github.com/AustinBoath/OpenStreetMap-Realms/releases/download/desktop-dev-"+build+"/OpenStreetMap-Realms-Setup.exe");
     var result=http.send(HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(10)).build(),HttpResponse.BodyHandlers.ofFile(file));
     if(result.statusCode()!=200||Files.size(file)<100000)throw new java.io.IOException("Installer download failed");
     new ProcessBuilder(file.toString()).start();
    }catch(Exception e){SwingUtilities.invokeLater(()->JOptionPane.showMessageDialog(null,"Update failed: "+e.getMessage()));}},"realms-update-download");
    download.setDaemon(true);download.start();
   });
  }catch(Exception e){System.err.println("Update check: "+e);}},"realms-update-check");
  t.setDaemon(true);t.start();
 }
}
