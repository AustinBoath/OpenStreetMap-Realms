package realms;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.function.*;
import javax.imageio.ImageIO;
import javax.swing.*;

import static realms.MinecraftWorld.*;

final class MinecraftScan {
    record Bounds(int x,int z,int width,int height){
        static final Bounds ALL=new Bounds(0,0,0,0);
        int left(){return x-width/2;}
        int top(){return z-height/2;}
        boolean intersects(int a,int b,int size){
            return width==0 || (a<left()+width && b<top()+height && a+size>left() && b+size>top());
        }
        String value(){return x+","+z+","+width+","+height;}
        static Bounds load(GeoDb db)throws Exception{
            String[] v=db.getMeta("mc.area",ALL.value()).split(",");
            return new Bounds(Integer.parseInt(v[0]),Integer.parseInt(v[1]),Integer.parseInt(v[2]),Integer.parseInt(v[3]));
        }
        byte[] ocean(byte[] tile,int zoom,int tx,int ty)throws IOException{
            if(width==0)return tile;
            double span=WIDTH/(1<<zoom),scale=256/span;
            int l=(int)Math.round((left()+WIDTH/2-tx*span)*scale);
            int t=(int)Math.round((top()+WIDTH/2-ty*span)*scale);
            int r=(int)Math.round((left()+width+WIDTH/2-tx*span)*scale);
            int b=(int)Math.round((top()+height+WIDTH/2-ty*span)*scale);
            if(l<=0 && t<=0 && r>=256 && b>=256)return tile;
            var image=new BufferedImage(256,256,BufferedImage.TYPE_INT_ARGB);
            var g=image.createGraphics();
            g.setColor(new Color(0xaad3df));g.fillRect(0,0,256,256);
            if(r>0 && b>0 && l<256 && t<256){
                g.clipRect(l,t,r-l,b-t);
                g.setComposite(AlphaComposite.Src);
                g.drawImage(ImageIO.read(new ByteArrayInputStream(tile)),0,0,null);
            }
            g.dispose();
            return png(image);
        }
    }
    static byte[] png(BufferedImage image)throws IOException{
        var out=new ByteArrayOutputStream();ImageIO.write(image,"png",out);return out.toByteArray();
    }
    record Plan(Path folder,Bounds bounds){}
    record Report(int scanned,int added,int skipped,boolean stopped,String firstError){
        public String toString(){
            return (stopped?"Paused":"Finished")+" • "+scanned+" chunks read • "+added+" new or repaired\n"
                +skipped+" unreadable or unsupported"+(firstError.isBlank()?"":"\n"+firstError);
        }
    }
    static Report run(Path planet,PlanetMeta meta,Plan plan,BooleanSupplier stop,Consumer<String> progress)throws Exception{
        var region=plan.folder.toRealPath();
        Bounds area=plan.bounds;
        List<Path> files;
        try(var stream=Files.list(region)){
            files=stream.filter(p->Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&MinecraftAnvil.REGION.matcher(p.getFileName().toString()).matches()).sorted().toList();
        }
        if(files.isEmpty())throw new IOException("No Java region files found in "+region);
        Path raster=planet.resolve("survey");
        Files.createDirectories(raster);
        int scanned=0,added=0,errors=0,visited=0;
        String firstError="";
        double nearest=Double.POSITIVE_INFINITY;
        int focusX=area.x,focusZ=area.z;
        Path database=planet.resolve("db");
        long expected;
        boolean regenerated=false;
        try(var db=new GeoDb(database)){
            String previous=db.getMeta("mc.source","");
            if(!previous.isEmpty()&&!previous.equals(region.toString()))
                throw new IOException("This realm was scanned from "+previous+". Use a separate planet for a different save.");
            long owner=new Accounts(db).list().stream().filter(Accounts.User::isAdmin).findFirst().orElseThrow().id();
            progress.accept("Checking Minecraft coastlines…");
            MinecraftWater.upgrade(db,owner,s->progress.accept(s.message()));
            MinecraftWater.simplifyExisting(db,owner);
            for(Path p:files){
                if(stop.getAsBoolean())break;
                visited++;
                var m=MinecraftAnvil.REGION.matcher(p.getFileName().toString());m.matches();
                int rx=Integer.parseInt(m.group(1)),rz=Integer.parseInt(m.group(2));
                if(Math.abs(rx)>39135||Math.abs(rz)>39135||!area.intersects(rx*512,rz*512,512))continue;
                progress.accept("Region "+visited+" of "+files.size()+"   •   "+scanned+" chunks read   •   "+errors+" skipped");
                Path target=raster.resolve(rx+","+rz+".png");
                BufferedImage image=Files.isRegularFile(target)?ImageIO.read(target.toFile()):null;
                if(image==null)image=new BufferedImage(512,512,BufferedImage.TYPE_INT_ARGB);
                var chunks=new ArrayList<Chunk>();
                try(RandomAccessFile f=new RandomAccessFile(p.toFile(),"r")){
                    int[] locations=new int[1024];
                    for(int i=0;i<1024;i++)locations[i]=f.readInt();
                    for(int i=0;i<1024;i++){
                        if(stop.getAsBoolean())break;
                        int x=rx*32+i%32,z=rz*32+i/32;
                        if(locations[i]==0||!area.intersects(x*16,z*16,16)||Math.max(Math.abs(x),Math.abs(z))>=1252344)continue;
                        try{
                            var surface=MinecraftAnvil.read(f,region,locations[i],x,z);
                            if(surface==null)continue;
                            image.setRGB((i%32)*16,(i/32)*16,16,16,surface.rgb(),0,16);
                            chunks.add(surface.chunk());scanned++;
                            double distance=Math.hypot(x*16+8-area.x,z*16+8-area.z);
                            if(distance<nearest){nearest=distance;focusX=x*16+8;focusZ=z*16+8;}
                        }catch(IOException e){
                            errors++;if(firstError.isEmpty())firstError=p.getFileName()+" • "+e.getMessage();
                        }
                    }
                }catch(IOException e){errors++;if(firstError.isEmpty())firstError=p.getFileName()+" • "+e;continue;}
                if(chunks.isEmpty())continue;
                if(previous.isEmpty()){db.setMeta("mc.source",region.toString());previous=region.toString();}
                added+=importSaved(db,owner,chunks,true);
                Path temp=Files.createTempFile(raster,"surface",".part");
                try{
                    ImageIO.write(image,"png",temp.toFile());
                    Files.move(temp,target,StandardCopyOption.REPLACE_EXISTING);
                }finally{Files.deleteIfExists(temp);}
            }
            if(scanned>0 || errors==0 && !stop.getAsBoolean()){
                db.setMeta("mc.area",area.value());
                meta.lat=lat(area.width==0?focusZ:area.z);meta.lon=lon(area.width==0?focusX:area.x);
                meta.zoom=area.width==0?16:Math.clamp((int)Math.floor(Math.log(WIDTH*2/Math.max(area.width,area.height))/Math.log(2)),14,19);
                meta.save(planet);
            }
            if(!"2".equals(db.getMeta("mc.graph",""))){
                regenerated=true;
                progress.accept("Joining roads and simplifying village paths…");
                db.bulkLoad(owner,"Minecraft • network",true,MinecraftRoads::rebuild);
            }
            expected=db.dataVersion.get();
        }
        progress.accept("Reopening the map and checking saved data…");
        if(added>0||regenerated)WorldLibrary.compact(planet);
        MinecraftRecovery.verify(database,expected,true);
        return new Report(scanned,added,errors,stop.getAsBoolean(),firstError);
    }

    // A rescan may add missing road cells. Never replace a mapped feature or recreate a user-deleted edge.
    static int importSaved(GeoDb db,long owner,List<Chunk> chunks)throws Exception{
        return importSaved(db,owner,chunks,false);
    }
    static int importSaved(GeoDb db,long owner,List<Chunk> chunks,boolean defer)throws Exception{
        var fresh=new ArrayList<Chunk>();
        var repairs=new ArrayList<Chunk>();
        try(var c=db.conn();var find=c.prepareStatement("SELECT cells FROM mc_chunks WHERE filename=?")){
            for(var chunk:chunks){
                find.setString(1,chunk.name());
                try(var r=find.executeQuery()){
                    if(!r.next()){fresh.add(chunk);continue;}
                    byte[] old=r.getBytes(1);boolean changed=false;
                    for(int i=0;i<256;i++)if((old[i]==0 && chunk.cells()[i]>=4)||(old[i]==5&&chunk.cells()[i]==10)){old[i]=chunk.cells()[i];changed=true;}
                    if(changed)repairs.add(new Chunk(chunk.name(),chunk.x(),chunk.z(),old));
                }
            }
        }
        if(fresh.isEmpty()&&repairs.isEmpty())return 0;
        // Exploring open ocean adds samples but changes no vector tiles. Avoid a full
        // Carto reload, changeset and cache invalidation for these batches.
        if(repairs.isEmpty() && fresh.stream().allMatch(MinecraftWater::allWater)){
            synchronized(db.writeLock){
                try(var c=db.conn();var save=c.prepareStatement("INSERT INTO mc_chunks(filename,cells) VALUES(?,?)")){
                    c.setAutoCommit(false);
                    try{
                        for(var ch:fresh){
                            save.setString(1,ch.name());save.setBytes(2,ch.cells());save.addBatch();
                        }
                        save.executeBatch();c.commit();
                    }catch(Exception failure){c.rollback();throw failure;}
                }
            }
            return fresh.size();
        }
        db.bulkLoad(owner,"Minecraft • Overworld survey",true,b->{
            try(var save=b.transaction().prepareStatement("MERGE INTO mc_chunks(filename,cells) KEY(filename) VALUES(?,?)");
                var find=b.transaction().prepareStatement("SELECT cells FROM mc_chunks WHERE filename=?")){
                for(var chunk:fresh){
                    save.setString(1,chunk.name());save.setBytes(2,chunk.cells());save.executeUpdate();
                }
                for(var chunk:repairs){
                    save.setString(1,chunk.name());save.setBytes(2,chunk.cells());save.executeUpdate();
                }
                MinecraftWater.update(b,fresh);
                fresh.addAll(repairs);
                boolean relevant=false;
                for(var ch:fresh)for(byte cell:ch.cells())if(cell>=4){relevant=true;break;}
                if(relevant){
                    if(defer)try(var s=b.transaction().createStatement()){s.executeUpdate("MERGE INTO meta(k,v) KEY(k) VALUES('mc.graph','pending')");}
                    else MinecraftRoads.rebuild(b);
                }
                // Invalidate only tiles covering surveyed regions and the road lookup halo.
                var affected=new HashSet<MinecraftWater.Point>();
                for(var ch:fresh)affected.add(new MinecraftWater.Point(ch.x()>>5,ch.z()>>5));
                for(var region:affected){
                    int x=region.x()*512,z=region.z()*512;
                    b.dirty.rect((int)Math.round(lat(z+528)*1e7),(int)Math.round(lon(x-16)*1e7),
                                 (int)Math.round(lat(z-16)*1e7),(int)Math.round(lon(x+528)*1e7));
                }
            }
        });
        return fresh.size();
    }

    static Plan choose(Component parent){
        JFileChooser picker=new JFileChooser(MinecraftSetup.defaultGame().resolve("saves").toFile());
        picker.setDialogTitle("Choose a closed Java world or server backup");
        picker.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if(picker.showOpenDialog(parent)!=JFileChooser.APPROVE_OPTION)return null;
        Path folder;
        try{folder=MinecraftAnvil.regions(picker.getSelectedFile().toPath());}
        catch(IOException e){JOptionPane.showMessageDialog(parent,e.getMessage());return null;}
        var all=new JCheckBox("Scan all saved chunks",true);
        var x=new JSpinner(new SpinnerNumberModel(0,-19000000,19000000,1));
        var z=new JSpinner(new SpinnerNumberModel(0,-19000000,19000000,1));
        var w=new JSpinner(new SpinnerNumberModel(5000,1,2000000,1));
        var h=new JSpinner(new SpinnerNumberModel(5000,1,2000000,1));
        var form=new JPanel(new GridLayout(0,2,8,6));
        Object[] fields={"Centre X",x,"Centre Z",z,"Width (blocks)",w,"Height (blocks)",h};
        for(Object field:fields)form.add(field instanceof String label?new JLabel(label):(JComponent)field);
        for(Component c:form.getComponents())c.setEnabled(false);
        all.addActionListener(e->{for(Component c:form.getComponents())c.setEnabled(!all.isSelected());});
        Object[] message={"Use the same world as this planet. Close Minecraft or select a backup.",folder.toString(),all,
            "Untick to choose a rectangle. Outside it, the map shows ocean.",form,
            "Your save stays untouched. Scan all again to remove the ocean mask."};
        if(JOptionPane.showConfirmDialog(parent,message,"Map a saved Overworld",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return null;
        return new Plan(folder,all.isSelected()?Bounds.ALL:new Bounds((int)x.getValue(),(int)z.getValue(),(int)w.getValue(),(int)h.getValue()));
    }

    static void show(Launcher owner,PlanetManager pm,String id,Plan plan,Runnable refresh){
        JDialog dialog=new JDialog(owner,"Scanning saved Minecraft chunks",true);
        var stop=new java.util.concurrent.atomic.AtomicBoolean();
        JLabel text=new JLabel("Finding saved regions…");
        JButton pause=new JButton("Stop after current batch");
        pause.addActionListener(e->{stop.set(true);pause.setEnabled(false);text.setText("Finishing the current batch…");});
        var panel=new JPanel(new BorderLayout(10,12));
        panel.setBorder(BorderFactory.createEmptyBorder(20,22,20,22));
        panel.add(text);panel.add(pause,BorderLayout.SOUTH);
        dialog.add(panel);dialog.setSize(510,145);dialog.setLocationRelativeTo(owner);
        dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        new SwingWorker<Report,Void>(){
            protected Report doInBackground()throws Exception{
                SwingUtilities.invokeLater(()->text.setText("Backing up your map before scanning…"));
                boolean upgrading=!pm.get(id).shoreBackup;
                var meta=pm.prepareToOpen(id);
                if(!upgrading)pm.backup(id,"before-minecraft-scan");
                return MinecraftScan.run(pm.dir(id),meta,plan,stop::get,msg->SwingUtilities.invokeLater(()->text.setText(msg)));
            }
            protected void done(){
                dialog.dispose();refresh.run();
                try{JOptionPane.showMessageDialog(owner,get()+"\nOpen the planet to view the map.");}
                catch(Exception e){MinecraftRecovery.failure(owner,e.getCause());}
            }
        }.execute();
        dialog.setVisible(true);
    }
}
