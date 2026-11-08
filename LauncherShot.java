package realms;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.*;

public class LauncherShot {
    static void shot(Launcher l, String name) throws Exception {
        Thread.sleep(600);
        Point p = l.getLocationOnScreen();
        BufferedImage im = new Robot().createScreenCapture(new Rectangle(p.x, p.y, l.getWidth(), l.getHeight()));
        ImageIO.write(im, "png", new File("/tmp/launcher_" + name + ".png"));
    }
    public static void main(String[] a) throws Exception {
        Path home = Files.createTempDirectory("realms ui ");
        System.setProperty("realms.home", home.toString());
        System.setProperty("realms.web", "/home/claude/realms/web");
        PlanetManager pm = new PlanetManager();
        pm.create("Arhet", "ENDLESS_OCEAN", "admin", "pw1234");
        PlanetMeta second = pm.create("Test Sandbox", "SANDBOX", "admin", "pw1234");
        final Launcher[] L = new Launcher[1];
        SwingUtilities.invokeAndWait(() -> { L[0] = new Launcher(); L[0].setVisible(true); });
        shot(L[0], "1_stopped");
        Method start = Launcher.class.getDeclaredMethod("openPlanet"); start.setAccessible(true);
        SwingUtilities.invokeAndWait(() -> { try { start.invoke(L[0]); } catch (Exception e) { throw new RuntimeException(e); } });
        Thread.sleep(3500);
        shot(L[0], "2_running");
        var cs = java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:2014/health")).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        System.out.println("launcher opened planet; /health -> " + cs.statusCode() + " " + cs.body().trim());
        Method closeM = Launcher.class.getDeclaredMethod("closePlanet"); closeM.setAccessible(true);
        SwingUtilities.invokeAndWait(() -> { try { closeM.invoke(L[0]); } catch (Exception e) { throw new RuntimeException(e); } });
        Thread.sleep(3000);
        try { java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:2014/health")).build(), java.net.http.HttpResponse.BodyHandlers.ofString()); System.out.println("STILL UP (bad)"); }
        catch (Exception e) { System.out.println("launcher closed planet; server is down"); }
        System.exit(0);
    }
}
