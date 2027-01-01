package realms;

import java.awt.*;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.*;

/** Offline upgrade, also available when the live bridge or game is unavailable. */
final class MinecraftUpgrade {
    record Step(String message,int done,int total){}
    static boolean run(PlanetManager pm,String id,Consumer<Step> progress)throws Exception{
        PlanetMeta meta=pm.get(id);
        if(!meta.minecraft())throw new IllegalArgumentException("Choose a Minecraft planet.");
        if(!meta.shoreBackup)progress.accept(new Step("Backing up your planet…",0,0));
        pm.prepareToOpen(id);
        progress.accept(new Step("Checking saved chunks…",0,0));
        var path=pm.dir(id).resolve("db");
        long version;
        try(var db=new GeoDb(path)){
            if("1".equals(db.getMeta("mc.shore",""))&&"2".equals(db.getMeta("mc.graph","")))return false;
        }
        if(meta.shoreBackup)pm.backup(id,"before-network");
        try(var db=new GeoDb(path)){
            long owner=new Accounts(db).list().stream().filter(Accounts.User::isAdmin).findFirst().orElseThrow().id();
            MinecraftWater.upgrade(db,owner,progress);
            MinecraftWater.simplifyExisting(db,owner);
            progress.accept(new Step("Connecting roads…",0,0));
            db.bulkLoad(owner,"Minecraft • network",true,MinecraftRoads::rebuild);
            version=db.dataVersion.get();
        }
        progress.accept(new Step("Checking the saved map…",0,0));
        progress.accept(new Step("Compacting the map database…",0,0));
        WorldLibrary.compact(pm.dir(id));
        MinecraftRecovery.verify(path,version,true);

        return true;
    }

    static void show(Launcher owner,PlanetManager pm,PlanetMeta planet,Runnable refresh,Runnable open){
        var dialog=new JDialog(owner,"Minecraft map",true);
        dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        var panel=new JPanel(new BorderLayout(0,14));
        panel.setBorder(BorderFactory.createEmptyBorder(20,24,20,24));
        var title=new JLabel("Updating "+planet.name);
        title.setFont(title.getFont().deriveFont(Font.BOLD,18f));
        title.setForeground(new Color(25,66,54));
        panel.add(title,BorderLayout.NORTH);
        var body=new JPanel(new BorderLayout(0,8));
        var label=new JLabel("Checking your planet…");
        var bar=new JProgressBar();
        bar.setIndeterminate(true);
        body.add(label,BorderLayout.NORTH);
        body.add(bar,BorderLayout.CENTER);
        panel.add(body,BorderLayout.CENTER);
        panel.add(new JLabel("Only the Realms map changes. Your Minecraft save stays untouched."),BorderLayout.SOUTH);
        dialog.add(panel);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        new SwingWorker<Boolean,Step>(){
            protected Boolean doInBackground()throws Exception{
                return MinecraftUpgrade.run(pm,planet.id,s->publish(s));
            }
            protected void process(List<Step> steps){
                Step s=steps.getLast();
                label.setText(s.message());
                bar.setIndeterminate(s.total()==0);
                if(s.total()>0){bar.setMaximum(s.total());bar.setValue(s.done());}
            }
            protected void done(){
                dialog.dispose();
                refresh.run();
                boolean changed;
                try{changed=get();}
                catch(Exception ex){
                    Throwable cause=ex.getCause()==null?ex:ex.getCause();
                    if(MinecraftRecovery.damaged(cause))MinecraftRecovery.failure(owner,cause);
                    else JOptionPane.showMessageDialog(owner,"The map update could not finish.\n"+cause.getMessage()+
                        "\nChoose Manage → Update Minecraft map to try again.","Map update",JOptionPane.ERROR_MESSAGE);
                    return;
                }
                if(open!=null)open.run();
                else JOptionPane.showMessageDialog(owner,changed?"Roads and coastlines are ready. Open the planet to explore.":"This map is already up to date.",
                    "Minecraft map",JOptionPane.INFORMATION_MESSAGE);
            }
        }.execute();
        dialog.setVisible(true);
    }
}
