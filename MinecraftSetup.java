package realms;

import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import static realms.MinecraftWorld.MOD;

/** A local JourneyMap instance, its day map and a short-lived, world-specific signal. */
final class MinecraftSetup {
    static Path defaultGame(){
        String app=System.getenv("APPDATA");
        return app!=null?Path.of(app,".minecraft"):Path.of(System.getProperty("user.home"),
            System.getProperty("os.name").contains("Mac")?"Library/Application Support/minecraft":".minecraft");
    }
    private record Heartbeat(long stamp,String signal){}
    private static Heartbeat heartbeat(Path day){
        if(day!=null)try{
            Path file=day.resolveSibling("realms-water").resolve("bridge.live");
            if(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)&&Files.size(file)<=128){
                long stamp=Files.getLastModifiedTime(file).toMillis(),age=System.currentTimeMillis()-stamp;
                if(age>=0 && age<15000){
                    String value=Files.readString(file);
                    if(value.startsWith("realms-26.2-"))return new Heartbeat(stamp,value);
                }
            }
        }catch(IOException ignored){}
        return new Heartbeat(0,"");
    }
    static String live(Path day){return heartbeat(day).signal;}
    static long pulse(Path day){return heartbeat(day).stamp;}
    static String signal(Path day){
        String value=live(day);
        return value.isEmpty()?"No live signal":value.equals(BridgeUpdate.SIGNAL)?"Minecraft connected • Bridge "+BridgeUpdate.VERSION:"Bridge update required";
    }
    static boolean imagery(Path day){
        if(day==null || !Files.isDirectory(day))return false;
        try(var files=Files.list(day)){
            return files.anyMatch(p->MinecraftWorld.REGION.matcher(p.getFileName().toString()).matches()
                && Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS));
        }catch(IOException e){return false;}
    }

    static List<Path> maps(Path game){
        Path data=game.resolve("journeymap/data");
        if(!Files.isDirectory(data))return List.of();
        var found=new ArrayList<Path>();
        try {
            Files.walkFileTree(data,EnumSet.noneOf(FileVisitOption.class),6,new SimpleFileVisitor<Path>(){
                public FileVisitResult preVisitDirectory(Path dir,java.nio.file.attribute.BasicFileAttributes attrs){
                    String name=dir.getFileName().toString().toLowerCase(Locale.ROOT);
                    if(name.equals("day") || name.equals("realms-water")){
                        Path day=dir.resolveSibling("day");
                        String dim=dir.getParent().getFileName().toString().toLowerCase(Locale.ROOT);
                        if((dim.contains("overworld")||dim.equals("dim0")||pulse(day)>0) && !found.contains(day))found.add(day);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if(name.matches("night|biome|surface|topo|[0-9]+") && data.relativize(dir).getNameCount()>3)
                        return FileVisitResult.SKIP_SUBTREE;
                    return FileVisitResult.CONTINUE;
                }
                public FileVisitResult visitFileFailed(Path p,IOException e){return FileVisitResult.CONTINUE;}
            });
        }catch(IOException ignored){}
        found.sort(Comparator.comparingLong(MinecraftSetup::pulse).reversed());
        return found;
    }

    static void install(Path game,boolean replace)throws IOException{
        Path mods=game.resolve("mods");
        if(!Files.isDirectory(game))throw new IOException("Choose the game folder containing your Fabric instance first.");
        Files.createDirectories(mods);
        Path target=mods.resolve(MOD);
        try(var in=MinecraftSetup.class.getResourceAsStream("/"+MOD)){
            if(in==null)throw new IOException("This build is missing its companion. Reinstall the current desktop build.");
            Path tmp=Files.createTempFile(mods,"realms-",".part");
            try{
                Files.copy(in,tmp,StandardCopyOption.REPLACE_EXISTING);
                if(replace)Files.move(tmp,target,StandardCopyOption.REPLACE_EXISTING);
                else Files.move(tmp,target);
            }finally{Files.deleteIfExists(tmp);}
        }
    }

    private Path game=defaultGame(),result;
    private final JComboBox<Path> worlds=new JComboBox<>();
    private final JLabel path=new JLabel(),status=new JLabel(),feedback=new JLabel(" ");
    private final JButton finish=new JButton("Link this world");
    private final JDialog dialog;
    private final Path locked;
    private long checking=-1;
    private boolean scanning;
    private int generation;
    private Path selected(){return (Path)worlds.getSelectedItem();}
    private void refresh(){
        Path day=selected();
        long stamp=pulse(day);
        boolean ready=imagery(day);
        finish.setEnabled(locked!=null || ready || (stamp>0 && Files.isDirectory(day)));
        boolean live=stamp>0 && (checking<0 || stamp>checking);
        if(live)checking=-1;
        status.setForeground(live?new Color(16,112,68):new Color(145,78,12));
        String state=live?signal(day):checking>=0 && System.currentTimeMillis()-checking<12000?
            "Waiting for a fresh signal…":"No live signal • enter this Overworld with the bridge";
        status.setText(day==null?"Waiting for a JourneyMap world…":state);
        if(day!=null)feedback.setText(ready?"Day map available • saved imagery works offline":"Waiting for day tiles • explore and save your world");
        else feedback.setText("Select the game folder or browse to an Overworld day folder.");
    }
    private void scan(){
        if(scanning || locked!=null)return;
        scanning=true;
        int ticket=generation;
        Path current=game;
        new SwingWorker<List<Path>,Void>(){
            protected List<Path> doInBackground(){return maps(current);}
            protected void done(){
                scanning=false;
                if(ticket!=generation)return;
                try{
                    var found=get();
                    for(var day:found){
                        if(((DefaultComboBoxModel<Path>)worlds.getModel()).getIndexOf(day)<0)worlds.addItem(day);
                    }
                    refresh();
                }catch(Exception e){feedback.setText("Select your Overworld day folder manually.");}
            }
        }.execute();
    }
    private Path browse(){
        JFileChooser fc=new JFileChooser(game.toFile());
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        return fc.showOpenDialog(dialog)==JFileChooser.APPROVE_OPTION?fc.getSelectedFile().toPath().toAbsolutePath():null;
    }
    private void install(){
        Path target=game.resolve("mods").resolve(MOD);
        boolean existing=Files.exists(target);
        if(existing && JOptionPane.showConfirmDialog(dialog,"Replace the previous Realms companion in\n"+target+"?",
            "Update Fabric companion",JOptionPane.YES_NO_OPTION)!=JOptionPane.YES_OPTION)return;
        try{
            install(game,existing);
            JOptionPane.showMessageDialog(dialog,"Companion installed. Restart Minecraft with Fabric and open this world.\nLeave this guide open to watch for a signal.");
        }catch(IOException e){JOptionPane.showMessageDialog(dialog,e.getMessage(),"Installation failed",JOptionPane.ERROR_MESSAGE);}
    }
    private void setGame(Path folder){
        game=folder;generation++;
        path.setText(game.toString());path.setToolTipText(game.toString());
        if(locked==null){worlds.removeAllItems();scan();}
    }
    private MinecraftSetup(Launcher owner,Path linked){
        locked=linked;
        dialog=new JDialog(owner,"Minecraft setup • JourneyMap",true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel panel=new JPanel(new GridLayout(0,1,0,3));
        panel.setBorder(BorderFactory.createEmptyBorder(15,20,15,20));
        JLabel heading=new JLabel("Bring your Overworld into Realms");
        heading.setFont(heading.getFont().deriveFont(Font.BOLD,21f));
        heading.setForeground(new Color(25,66,54));
        panel.add(heading);
        panel.add(new JLabel("1   Start with Minecraft Java 26.2, Fabric, Fabric API and JourneyMap."));
        panel.add(path);
        JPanel tools=new JPanel(new GridLayout(1,2,8,0));
        JButton change=new JButton("Choose game folder…"),install=new JButton("Install / update companion");
        tools.add(change);tools.add(install);panel.add(tools);
        change.addActionListener(e->{Path p=browse();if(p!=null)setGame(p.endsWith("mods")?p.getParent():p);});
        install.addActionListener(e->install());
        panel.add(new JLabel("2   Restart Minecraft. Enter the Overworld, explore and select your world below."));
        worlds.setPrototypeDisplayValue(Path.of("journeymap","data","sp","World","overworld","day"));
        worlds.setRenderer(new DefaultListCellRenderer(){
            public Component getListCellRendererComponent(JList<?> list,Object value,int index,boolean selected,boolean focus){
                Path data=game.resolve("journeymap/data");
                Object text=value instanceof Path p && p.startsWith(data)?data.relativize(p):value;
                return super.getListCellRendererComponent(list,text,index,selected,focus);
            }
        });
        worlds.addActionListener(e->{checking=-1;refresh();});
        panel.add(worlds);
        JPanel checks=new JPanel(new GridLayout(1,2,8,0));
        JButton manual=new JButton("Browse to day folder…"),test=new JButton("Test connection");
        checks.add(manual);checks.add(test);panel.add(checks);
        manual.addActionListener(e->{
            Path p=browse();if(p==null)return;
            Path day=p.endsWith("day")?p:p.resolve("day");
            if(!Files.isDirectory(day)){JOptionPane.showMessageDialog(dialog,"Choose the Overworld folder named day.");return;}
            worlds.addItem(day);worlds.setSelectedItem(day);
        });
        test.addActionListener(e->{checking=System.currentTimeMillis();scan();refresh();});
        panel.add(status);panel.add(feedback);
        panel.add(new JLabel("3   Explore in Satellite or Hybrid. Open Edit to trace borders in iD."));
        panel.add(new JLabel("Roads and water import once per chunk. Your later edits stay in place."));
        JPanel buttons=new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton cancel=new JButton("Cancel");
        cancel.addActionListener(e->dialog.dispose());
        buttons.add(cancel);buttons.add(finish);
        finish.addActionListener(e->{
            if(selected()==null)return;
            if(locked==null && pulse(selected())==0 && JOptionPane.showConfirmDialog(dialog,
                "No live signal. Link this saved map offline and connect later?","Use saved imagery",
                JOptionPane.YES_NO_OPTION)!=JOptionPane.YES_OPTION)return;
            result=selected();dialog.dispose();
        });
        if(locked!=null){
            for(Path p=linked.getParent();p!=null && p.getFileName()!=null;p=p.getParent())
                if(p.endsWith("journeymap")){game=p.getParent();break;}
            worlds.addItem(locked);worlds.setEnabled(false);manual.setEnabled(false);
            finish.setText("Open my map");
        }
        setGame(game);
        dialog.add(panel);dialog.add(buttons,BorderLayout.SOUTH);
        dialog.pack();dialog.setSize(605,Math.max(500,dialog.getHeight()));
        dialog.setLocationRelativeTo(owner);
    }
    static Path choose(Launcher owner,Path linked){
        var setup=new MinecraftSetup(owner,linked);
        var timer=new javax.swing.Timer(2000,e->{setup.refresh();setup.scan();});
        setup.refresh();timer.start();
        try{setup.dialog.setVisible(true);return setup.result;}
        finally{timer.stop();}
    }
}
