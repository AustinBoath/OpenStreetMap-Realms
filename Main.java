package realms;

import javax.swing.*;
import java.nio.file.*;
import java.util.*;

/** Entry point. Double-click the exe -> launcher window. "--serve <planet-id>" runs one planet without a window (servers, scripts). */
public final class Main {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("--version")) { System.out.println(Version.NAME + " " + Version.APP + " (engine " + Version.ENGINE + ", planet format " + Version.FORMAT + ")"); return; }
        if (args.length > 1 && args[0].equals("--serve")) {
            System.setProperty("java.awt.headless", "true");
            PlanetManager pm = new PlanetManager();
            PlanetMeta meta = pm.prepareToOpen(args[1]);
            PlanetRuntime rt = new PlanetRuntime(meta, pm.dir(meta.id));
            rt.start();
            System.out.println("Planet \"" + meta.name + "\" is running at " + rt.url());
            Runtime.getRuntime().addShutdownHook(new Thread(rt::close));
            Thread.sleep(Long.MAX_VALUE);
            return;
        }
        try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); } catch (Exception ignored) {}
        Files.createDirectories(Dirs.planets());
        SwingUtilities.invokeLater(() -> { Launcher window=new Launcher(); window.setVisible(true); ReleaseNotes.onLaunch(window); });
    }
}
