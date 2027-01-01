package realms;

import java.awt.*;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.*;
import javax.swing.*;

/** Desktop only. The installed build changes after restart, not when an update is downloaded. */
final class ReleaseNotes {
    static boolean due(Path file,String version) throws IOException {
        return !Files.exists(file)||!Files.readString(file).equals(version);
    }
    static void once(Path file,String version,Runnable popup) throws IOException {
        if(!due(file,version))return;
        popup.run();
        Files.writeString(file,version);
    }
    static void onLaunch(Launcher window) {
        try {
            once(Dirs.home().resolve("last-news.txt"),Version.APP+" • "+Updater.installed(),()->show(window));
        }catch(IOException e){System.err.println("Release notes: "+e);}
    }

    static JPanel card(){
        Color pine=new Color(25,66,54),cream=new Color(250,248,239);
        JPanel card=new JPanel(new BorderLayout());
        card.setBackground(cream);
        JLabel heading=new JLabel("<html><body style='width:360px'>"
            +"<font color='#ffc66a'><b>WHAT’S NEW &nbsp; / &nbsp; "+Updater.installed()+"</b></font>"
            +"<h1>Minecraft worlds</h1>"
            +"Realms finds Java saves automatically. Open a world to map it.</body></html>");
        heading.setOpaque(true);
        heading.setBackground(pine);
        heading.setForeground(cream);
        heading.setBorder(BorderFactory.createEmptyBorder(18,24,20,24));
        card.add(heading,BorderLayout.NORTH);
        JLabel changes=new JLabel("""
            <html><body style='width:360px'>
            <b>Keep your existing edits</b><br>
            Close Minecraft. Before opening a fresh save entry, select your standalone map in Minecraft worlds and choose Move map to save. Pick its original save.
            <br><br><b>Check before sharing</b><br>
            Maps now travel with the save. Exclude the OpenStreetMap-Realms folder before sharing a world to keep accounts and backups private.
            <br><br><b>Explore the map</b><br>
            Try the new road junctions and beach mapping. Pin favourites, sort by recent use automatically and reclaim space with Compress World.
            </body></html>
            """);
        changes.setFont(new Font(Font.SANS_SERIF,Font.PLAIN,14));
        changes.setForeground(pine);
        changes.setBorder(BorderFactory.createEmptyBorder(18,24,12,24));
        card.add(changes,BorderLayout.CENTER);
        return card;
    }

    static void show(Launcher owner){
        var dialog=new JDialog(owner,"What’s new in "+Version.NAME,true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var body=card();
        var buttons=new JPanel(new FlowLayout(FlowLayout.RIGHT,10,10));
        buttons.setBackground(body.getBackground());
        var close=Launcher.button("Got it",new Color(232,229,216),new Color(25,66,54));
        var create=Launcher.button("New Minecraft planet…",new Color(25,66,54),Color.WHITE);
        close.addActionListener(e->dialog.dispose());
        create.addActionListener(e->{dialog.dispose();SwingUtilities.invokeLater(()->owner.newPlanet(true));});
        buttons.add(close);buttons.add(create);
        dialog.getRootPane().setDefaultButton(close);
        dialog.getRootPane().registerKeyboardAction(e->dialog.dispose(),KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE,0),JComponent.WHEN_IN_FOCUSED_WINDOW);
        var scroll=new JScrollPane(body);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        dialog.add(scroll,BorderLayout.CENTER);
        dialog.add(buttons,BorderLayout.SOUTH);
        dialog.pack();
        var screen=GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        dialog.setSize(Math.min(screen.width,dialog.getWidth()+20),Math.min(screen.height-35,dialog.getHeight()));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }
}
