package realms;

import javax.swing.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.security.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.zip.*;

final class Updater {
    static final String REPO="AustinBoath/OpenStreetMap-Realms";
    static final String PACKAGE="OpenStreetMap-Realms-dev-windows-x64.zip";
    static final AtomicBoolean installing=new AtomicBoolean();
    static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL).build();
    static final Path ROOT=Path.of(System.getProperty("realms.install",Dirs.web().getParent().toString()));
    static long build(Path dir){
        try{return Long.parseLong(Files.readString(dir.resolve("build-number.txt")).trim());}
        catch(Exception ignored){return 0;}
    }
    static long current(){return build(Dirs.web().getParent());}
    static String installed(){return current()==0?"Portable · "+Version.APP:"Build "+current();}
    record Release(long build,long size,String digest){
        URI url(){return URI.create("https://github.com/"+REPO+"/releases/download/desktop-dev-"+build+"/"+PACKAGE);}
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
                if(PACKAGE.equals(a.get("name"))&&"uploaded".equals(a.get("state")))
                    best=new Release(number,((Number)a.get("size")).longValue(),String.valueOf(a.get("digest")));
            }
        }
        if(best==null)throw new IllegalStateException("No update package found on GitHub.");
        return best;
    }

    static void extract(Path archive,Path dest,long number)throws Exception{
        long remaining=1024L*1024*1024;
        int entries=0;
        byte[] block=new byte[65536];
        try(var zip=new ZipInputStream(new BufferedInputStream(Files.newInputStream(archive)))){
            ZipEntry entry;
            while((entry=zip.getNextEntry())!=null){
                String name=entry.getName(),prefix="OpenStreetMap-Realms/";
                if(++entries>60000||!name.startsWith(prefix)||name.contains("\\")||name.contains(":"))
                    throw new IOException("Unexpected package path");
                String relative=name.substring(prefix.length());
                if(relative.isEmpty()&&entry.isDirectory())continue;
                if(relative.startsWith("/")||Arrays.asList(relative.split("/")).contains(".."))
                    throw new IOException("Invalid relative path");
                Path out=dest.resolve(relative).normalize();
                if(!out.startsWith(dest)||out.equals(dest))throw new IOException("Unsafe package path");
                if(entry.isDirectory()){Files.createDirectories(out);continue;}
                Files.createDirectories(out.getParent());
                try(var file=Files.newOutputStream(out,StandardOpenOption.CREATE_NEW)){
                    int n;
                    while((n=zip.read(block))!=-1){
                        if((remaining-=n)<0)throw new IOException("Package too large");
                        file.write(block,0,n);
                    }
                }
            }
        }
        if(build(dest)!=number)throw new IOException("Wrong build number");
        for(String path:List.of("runtime/bin/javaw.exe","lib/realms-1.3.0.jar","lib/h2.jar",
            "web/id/iD.min.js","web/leaflet/leaflet.js","carto/project.xml","carto/renderer/worker.py",
                "native/pg/bin/postgres.exe","native/pg/bin/initdb.exe","native/pg/bin/pg_ctl.exe",
                "native/pg/lib/postgis-3.dll","native/osm/osm2pgsql.exe","native/mapnik/realms-mapnik.exe",
                "native/mapnik/proj.db","native/fonts/NotoSans-Regular.ttf")){
            Path f=dest.resolve(path);
            if(!Files.isRegularFile(f)||Files.size(f)==0)throw new IOException("Missing "+path);
        }
        try(var jar=new java.util.jar.JarFile(dest.resolve("lib/realms-1.3.0.jar").toFile())){
            if(jar.getEntry("realms/Main.class")==null)throw new IOException("Missing launcher");
        }
    }

    static void install(Path root,Release release,InputStream body,Consumer<String> progress)throws Exception{
        if(release.size<=0||release.size>512L*1024*1024||!release.digest.matches("sha256:[0-9a-f]{64}"))
            throw new IOException("Missing or invalid update metadata");
        Path updates=Files.createDirectories(root.resolve("realms-updates"));
        Path target=updates.resolve(Long.toString(release.build));
        Path temp=Files.createTempDirectory(updates,"pending-");
        try{
            Path zip=temp.resolve("update.zip");
            MessageDigest hash=MessageDigest.getInstance("SHA-256");
            long received=0;
            try(var file=Files.newOutputStream(zip)){
                byte[] buf=new byte[65536];int n,last=-1;
                while((n=body.read(buf))!=-1){
                    received+=n;
                    if(received>release.size)throw new IOException("Unexpected download size");
                    file.write(buf,0,n);hash.update(buf,0,n);
                    int pct=(int)(100*received/release.size);
                    if(pct!=last){progress.accept("Downloading "+pct+"%");last=pct;}
                }
            }
            progress.accept("Verifying…");
            if(received!=release.size||!release.digest.equals("sha256:"+HexFormat.of().formatHex(hash.digest())))
                throw new IOException("Download incomplete or checksum incorrect");
            progress.accept("Installing…");
            Path stage=Files.createDirectory(temp.resolve("files"));
            extract(zip,stage,release.build);
            if(Files.exists(target))throw new IOException("Build already installed. Reopen Realms to use it.");
            Files.move(stage,target,StandardCopyOption.ATOMIC_MOVE);
            if(build(target)!=release.build)throw new IOException("Installed build could not be verified");
        }finally{
            try{PlanetManager.deleteTree(temp);}catch(IOException e){System.err.println(e);}
        }
    }

    static void attach(Launcher window,JLabel label,JButton button){
        if (!System.getProperty("os.name","").startsWith("Windows")) {
            button.setText("Download updates");
            button.addActionListener(e -> {
                try { java.awt.Desktop.getDesktop().browse(URI.create("https://github.com/"+REPO+"/releases")); }
                catch(Exception ex) { JOptionPane.showMessageDialog(window,"Download updates from https://github.com/"+REPO+"/releases"); }
            });
            return;
        }
        new Updater(window,label,button);
    }
    final Launcher window;
    final JLabel label;
    final JButton button;
    Release available;
    Updater(Launcher window,JLabel label,JButton button){
        this.window=window;this.label=label;this.button=button;
        button.addActionListener(e->{if(available==null)check(true);else update();});
        if(current()>0)check(false);
    }
    void check(boolean manual){
        button.setEnabled(false);button.setText("Checking…");
        Thread.startVirtualThread(()->{
            try{
                var response=HTTP.send(HttpRequest.newBuilder(URI.create("https://api.github.com/repos/"+REPO+"/releases?per_page=100"))
                    .timeout(Duration.ofSeconds(30)).build(),HttpResponse.BodyHandlers.ofString());
                if(response.statusCode()!=200)throw new IOException("GitHub returned HTTP "+response.statusCode());
                Release next=latest(response.body());
                SwingUtilities.invokeLater(()->{
                    button.setEnabled(true);
                    if(next.build()>current()){
                        available=next;button.setText("Update to build "+next.build());
                        button.setToolTipText("Install in Realms. Your planets stay open. New code loads on your next launch.");
                    }else{
                        button.setText("Check for updates");
                        if(manual)label.setText(installed()+" · Up to date");
                    }
                });
            }catch(Exception ex){SwingUtilities.invokeLater(()->{
                button.setEnabled(true);button.setText("Check for updates");
                if(manual)JOptionPane.showMessageDialog(window,"Update check failed. "+ex.getMessage());
            });}
        });
    }
    void update(){
        if(!installing.compareAndSet(false,true))return;
        Release next=available;
        button.setEnabled(false);button.setText("Downloading…");
        Thread.startVirtualThread(()->{
            try{
                var request=HttpRequest.newBuilder(next.url()).timeout(Duration.ofMinutes(12)).build();
                var result=HTTP.send(request,HttpResponse.BodyHandlers.ofInputStream());
                try(var body=result.body()){
                    if(result.statusCode()!=200)throw new IOException("GitHub returned HTTP "+result.statusCode());
                    install(ROOT,next,body,s->SwingUtilities.invokeLater(()->button.setText(s)));
                }
                SwingUtilities.invokeLater(()->{
                    installing.set(false);
                    button.setText("Updated!");
                    label.setText("Build "+next.build()+" installed · Active next launch");
                    button.setToolTipText("Your current session is still running build "+current()+".");
                });
            }catch(Exception ex){
                SwingUtilities.invokeLater(()->{
                    installing.set(false);
                    button.setText("Retry update");button.setEnabled(true);
                    JOptionPane.showMessageDialog(window,"Update failed. "+ex.getMessage(),"Realms update",JOptionPane.ERROR_MESSAGE);
                });
            }
        });
    }
}
