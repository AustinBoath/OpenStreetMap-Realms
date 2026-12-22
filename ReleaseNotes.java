package realms;

import java.io.IOException;
import java.nio.file.*;
import javax.swing.*;

final class ReleaseNotes {
    static boolean due(Path file,String version) throws IOException {
        return !Files.exists(file)||!Files.readString(file).equals(version);
    }
    static void onLaunch(JFrame window) {
        Path file=Dirs.home().resolve("last-news.txt");
        String version=Version.APP+" • "+Updater.installed();
        try {
            if(!due(file,version))return;
            JOptionPane.showMessageDialog(window,"""
                <html><body style='width:340px;padding:8px'>
                <h2 style='color:#1e483d'>Your Minecraft world is on the map!</h2>
                <p>Explore a river in Minecraft, then follow its banks in Realms.
                Trace gravel paths and sealed roads in Carto, right down to the block.</p>
                <p><b>See every block.</b> Switch between Carto, JourneyMap Satellite and Hybrid.</p>
                <p><b>Draw your borders.</b> Trace towns, states and roads in iD over the terrain you explored.</p>
                <p><b>Get started</b> → New planet → Minecraft (Fabric 26.2).</p>
                </body></html>
                ""","What’s new in Realms "+version,JOptionPane.PLAIN_MESSAGE);
            Files.writeString(file,version);
        }catch(IOException e){System.err.println("Release notes: "+e);}
    }
}
