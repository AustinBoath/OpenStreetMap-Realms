package realms;

import java.nio.file.*;

/** Dev harness: java realms.DevServer <dir> <port> <user> <pass> <mode> [type]  - creates (or reuses) a planet and serves it until killed. */
public class DevServer {
    public static void main(String[] a) throws Exception {
        PlanetManager pm = new PlanetManager(Paths.get(a[0]));
        PlanetMeta meta;
        if (pm.list().isEmpty()) { meta = pm.create("Dev World", a.length > 5 ? a[5] : "SANDBOX", a[2], a[3]); } else meta = pm.list().get(0);
        meta.port = Integer.parseInt(a[1]);
        meta.accessMode = a[4];
        meta.registration = "OPEN";
        meta.save(pm.dir(meta.id));
        PlanetRuntime rt = new PlanetRuntime(meta, pm.dir(meta.id));
        rt.start();
        System.out.println("READY " + rt.url());
        Runtime.getRuntime().addShutdownHook(new Thread(rt::close));
        Thread.sleep(Long.MAX_VALUE);
    }
}
