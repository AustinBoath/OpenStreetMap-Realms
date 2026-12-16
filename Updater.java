package realms;

import javax.swing.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.security.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class Updater {
    static final String REPO="AustinBoath/OpenStreetMap-Realms";
    static final String SETUP="OpenStreetMap-Realms-Setup.exe";
    static final AtomicBoolean checking=new AtomicBoolean();
    static long current(){
        try{return Long.parseLong(Files.readString(Dirs.web().resolveSibling("build-number.txt")).trim());}
        catch(Exception e){return 0;}
    }
    static String installed(){return current()==0?"Portable · "+Version.APP:"Build "+current();}
    record Release(long build,long size,String digest){
        URI url(){return URI.create("https://github.com/"+REPO+"/releases/download/desktop-dev-"+build+"/"+SETUP);}
    }
    static Release latest(String json){
        Release best=null;
        for(Object item:(List<?>)Json.parse(json)){
            Map<?,?> r=(Map<?,?>)item;
            String tag=String.valueOf(r.get("tag_name"));
            if(Boolean.TRUE.equals(r.get("draft"))||!tag.matches("desktop-dev-[0-9]+"))continue;
            long number=Long.parseLong(tag.substring(12));
            if(best!=null&&number<=best.build())continue;
            for(Object obj:(List<?>)r.get("assets")){
                Map<?,?> a=(Map<?,?>)obj;
                if(SETUP.equals(a.get("name")))best=new Release(number,((Number)a.get("size")).longValue(),String.valueOf(a.get("digest")));
            }
        }
        if(best==null)throw new IllegalStateException("No Windows installer was found.");
        return best;
    }
    static void check(){if(current()>0)check(null,null);}
    static void check(Launcher parent,JButton button){
        if(!checking.compareAndSet(false,true)){
            if(parent!=null)JOptionPane.showMessageDialog(parent,"An update check is already running.");
            return;
        }
        if(button!=null){button.setEnabled(false);button.setText("Checking…");}
        Thread thread=new Thread(()->{
            try{
                HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build();
                var response=http.send(HttpRequest.newBuilder(URI.create("https://api.github.com/repos/"+REPO+"/releases?per_page=100"))
                    .timeout(Duration.ofSeconds(30)).build(),HttpResponse.BodyHandlers.ofString());
                if(response.statusCode()!=200)throw new java.io.IOException("GitHub returned HTTP "+response.statusCode());
                Release next=latest(response.body());
                if(next.build()<=current()){
                    if(button!=null)SwingUtilities.invokeLater(()->JOptionPane.showMessageDialog(parent,installed()+" is up to date."));
                    return;
                }
                boolean[] yes={false};
                SwingUtilities.invokeAndWait(()->{
                    yes[0]=JOptionPane.showConfirmDialog(parent,installed()+"  →  Build "+next.build()+"\nDownload and launch the Windows installer? Close running planets first.",
                        "Update Realms",JOptionPane.YES_NO_OPTION)==JOptionPane.YES_OPTION;
                    if(yes[0]&&button!=null)button.setText("Downloading…");
                });
                if(!yes[0])return;
                Path file=Files.createTempDirectory("realms-update-").resolve(SETUP);
                var result=http.send(HttpRequest.newBuilder(next.url()).timeout(Duration.ofMinutes(12)).build(),HttpResponse.BodyHandlers.ofFile(file));
                if(result.statusCode()!=200||Files.size(file)!=next.size())throw new java.io.IOException("Incomplete installer download");
                MessageDigest digest=MessageDigest.getInstance("SHA-256");
                try(var stream=new DigestInputStream(Files.newInputStream(file),digest)){stream.transferTo(java.io.OutputStream.nullOutputStream());}
                if(!next.digest().equals("sha256:"+HexFormat.of().formatHex(digest.digest())))throw new java.io.IOException("Installer checksum unavailable or incorrect");
                new ProcessBuilder(file.toString()).start();
            }catch(Exception e){
                System.err.println(e);
                if(button!=null||e instanceof java.io.IOException&&e.getMessage()!=null&&e.getMessage().startsWith("Installer"))
                    SwingUtilities.invokeLater(()->JOptionPane.showMessageDialog(parent,"Update failed. "+e.getMessage()));
            }finally{
                checking.set(false);
                if(button!=null)SwingUtilities.invokeLater(()->{button.setText("Check for updates");button.setEnabled(true);});
            }
        },"realms-updater");
        thread.setDaemon(true);
        thread.start();
    }
}
