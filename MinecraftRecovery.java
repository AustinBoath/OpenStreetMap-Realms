package realms;

import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.util.function.Consumer;
import javax.swing.*;
import org.h2.mvstore.MVStoreTool;

/** Never open the original database for writing. Publish only a checked, independent planet. */
final class MinecraftRecovery {
    static boolean damaged(Throwable e){
        for(;e!=null;e=e.getCause()){
            if(e instanceof SQLException sql && sql.getErrorCode()==90030)return true;
            if(e instanceof org.h2.mvstore.MVStoreException || String.valueOf(e.getMessage()).contains("File corrupted"))return true;
        }
        return false;
    }
    private static boolean occupancyError(Throwable e){
        for(;e!=null;e=e.getCause())if(String.valueOf(e.getMessage()).contains("Inconsistent occupancy info"))return true;
        return false;
    }
    static void failure(Launcher owner,Throwable e){
        if(e!=null)e.printStackTrace();
        JOptionPane.showMessageDialog(owner,damaged(e)?
            "Realms could not read this map database. Keep the original planet.\nChoose Manage → Recover Minecraft map to try a separate copy.\nYour Minecraft save is separate from the map database.":
            "Scan interrupted. "+e,"Map unavailable",JOptionPane.ERROR_MESSAGE);
    }

    static long verify(Path db,long expected,boolean full)throws SQLException{
        try(var c=DriverManager.getConnection(GeoDb.url(db)+";IFEXISTS=TRUE;ACCESS_MODE_DATA=r","sa","");
            var s=c.createStatement()){
            try(var rows=s.executeQuery("SELECT id FROM users WHERE role='admin' LIMIT 1")){
                if(!rows.next())throw new SQLException("No administrator in the map database.");
            }
            try(var rows=s.executeQuery("SELECT v FROM meta WHERE k='dataVersion'")){
                long actual=rows.next()?Long.parseLong(rows.getString(1)):0;
                if(expected>=0 && expected!=actual)throw new SQLException("The saved map version changed during reopening.");
            }
            if(full){
                s.execute("SET LAZY_QUERY_EXECUTION TRUE");
                for(String table:new String[]{"users","meta","mc_chunks","mc_roads","nodes","ways","way_nodes","relations",
                        "rel_members","changesets","node_hist","way_hist","rel_hist","tokens","concept_sources","concept_imports"}){
                    try(var rows=s.executeQuery("SELECT * FROM "+table)){
                        while(rows.next())rows.getObject(1);
                    }
                }
            }
            try(var rows=s.executeQuery("SELECT COUNT(*) FROM mc_chunks")){rows.next();return rows.getLong(1);}
        }
    }

    record Result(PlanetMeta planet,long chunks,boolean rollback){}
    static Result recover(PlanetManager pm,String id,Consumer<String> progress)throws Exception{
        PlanetMeta meta=pm.get(id);
        if(!meta.minecraft()||meta.format>Version.FORMAT)throw new IOException("Choose a supported Minecraft planet.");
        Path source=pm.dir(id),file=source.resolve("db/geo.mv.db");
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))throw new IOException("Map database missing. Check your planet backups.");
        Path work=Files.createTempDirectory(source.getParent(),".map-recovery-");
        try{
            Path copy=work.resolve("copy"),db=Files.createDirectories(copy.resolve("db"));
            Path candidate=db.resolve("geo.mv.db");
            progress.accept("Copying the map database…");
            Files.copy(file,candidate);
            progress.accept("Checking the copied map…");
            boolean rollback=false;
            long chunks;
            try{chunks=verify(db,-1,true);}
            catch(SQLException broken){
                if(!damaged(broken))throw broken;
                // Prefer the newest map. Older H2 builds can leave a wrong free-page
                // count even when all of the reachable map data is still readable.
                Path input=Files.move(candidate,work.resolve("source.mv.db"));
                long target=Long.MAX_VALUE;
                chunks=-1;
                if(occupancyError(broken)){
                    progress.accept("Rebuilding the latest map from readable pages…");
                    try{
                        org.h2.mvstore.MVStore.compact(input.toString(),candidate.toString(),false,new MinecraftStore());
                        chunks=verify(db,-1,true);
                    }catch(RuntimeException | SQLException failed){
                        failed.printStackTrace();
                    }
                }
                rollback=chunks<0;
                for(int i=0;chunks<0 && i<5 && target>=0;i++){
                    progress.accept("Checking saved database versions… "+(i+1)+" of 5");
                    long version;
                    try{version=MVStoreTool.rollback(input.toString(),target,Writer.nullWriter());}
                    catch(RuntimeException badStore){break;}
                    if(version<0 || version>target)break;
                    target=version-1;
                    Files.move(work.resolve("source.mv.db.temp"),candidate,StandardCopyOption.REPLACE_EXISTING);
                    try{chunks=verify(db,-1,true);break;}
                    catch(SQLException unreadable){if(!damaged(unreadable))throw unreadable;}
                }
                if(chunks<0)throw new IOException("No readable version found. Keep the original for recovery.\n"+
                    "Restore a known good backup to a duplicate, or create a new Minecraft planet from the saved world.\n"+
                    "A new scan cannot reconstruct manual iD edits.",broken);
            }
            progress.accept("Checking that the recovered planet can reopen…");
            try(var test=new GeoDb(db)){MinecraftScan.Bounds.load(test);}
            verify(db,-1,false);
            Files.createDirectories(copy.resolve("tilecache"));
            Files.createDirectories(copy.resolve("backups"));
            Files.createDirectories(copy.resolve("logs"));
            if(Files.isDirectory(source.resolve("survey")))PlanetManager.copyTree(source.resolve("survey"),copy.resolve("survey"));
            if(Files.isRegularFile(source.resolve("journeymap.path")))Files.copy(source.resolve("journeymap.path"),copy.resolve("journeymap.path"));
            meta.name="Recovered "+meta.name;
            meta.id=pm.uniqueId(PlanetManager.slug(meta.name));
            meta.port=pm.freePort();
            meta.created=System.currentTimeMillis()/1000;
            meta.save(copy);
            Files.move(copy,pm.dir(meta.id));
            return new Result(meta,chunks,rollback);
        }finally{PlanetManager.deleteTree(work);}
    }

    static void show(Launcher owner,PlanetManager pm,PlanetMeta meta,Runnable refresh){
        if(JOptionPane.showConfirmDialog(owner,"Try recovering “"+meta.name+"” as a separate planet?\n"+
            "The original stays in place. An older version may lack recent edits.\n"+
            "Allow space for two database copies plus the saved imagery.","Recover Minecraft map",
            JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
        var dialog=new JDialog(owner,"Recover Minecraft map",true);
        var label=new JLabel("Preparing a separate copy…",SwingConstants.CENTER);
        dialog.add(label);dialog.setSize(450,115);dialog.setLocationRelativeTo(owner);
        dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        new SwingWorker<Result,Void>(){
            protected Result doInBackground()throws Exception{
                return recover(pm,meta.id,msg->SwingUtilities.invokeLater(()->label.setText(msg)));
            }
            protected void done(){
                dialog.dispose();refresh.run();
                try{
                    var r=get();
                    JOptionPane.showMessageDialog(owner,"Open “"+r.planet.name+"” to review "+r.chunks+" saved chunks.\n"+
                        (r.rollback?"An earlier database version may be missing recent edits.\n":"")+"The original planet is unchanged.");
                }catch(Exception e){
                    Throwable cause=e.getCause()==null?e:e.getCause();
                    cause.printStackTrace();
                    JOptionPane.showMessageDialog(owner,"The original planet is unchanged.\n"+cause.getMessage(),"Recovery stopped",JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
        dialog.setVisible(true);
    }
}
