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
            +"<h1>Your bridge updates itself!</h1>"
            +"Open your Minecraft planet and Realms checks the companion for you.</body></html>");
        heading.setOpaque(true);
        heading.setBackground(pine);
        heading.setForeground(cream);
        heading.setBorder(BorderFactory.createEmptyBorder(18,24,20,24));
        card.add(heading,BorderLayout.NORTH);
        JLabel changes=new JLabel("""
            <html><body style='width:360px'>
            <b>One less download</b><br>
            When a linked world needs a new bridge, Realms backs up the old mod and installs the bundled version in your Minecraft instance.
            <br><br><b>Jump back into your world</b><br>
            Relaunch Minecraft with Fabric, enter the Overworld and choose Check again. Realms waits for the new bridge to connect before opening your map.
            <br><br><b>Mapping a saved world?</b><br>
            Offline scans still work without a mod. Use Manage → Scan saved Minecraft world to get started.
            <br><br><i>Your game version, other mods and world saves stay untouched.</i>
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
