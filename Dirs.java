package realms;

import java.nio.file.*;

/** Where things live. Planet data is kept OUTSIDE the install folder so upgrades never touch it. */
final class Dirs {
    private Dirs() {}

    static Path home() {
        String o = System.getProperty("realms.home");
        if (o != null && !o.isBlank()) return Paths.get(o);
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) {
            String ad = System.getenv("APPDATA");
            if (ad != null) return Paths.get(ad, "OpenStreetMap Realms");
        }
        return Paths.get(System.getProperty("user.home"), ".openstreetmap-realms");
    }

    static Path planets() { return home().resolve("planets"); }

    /** Bundled data files (Natural Earth for the Earth preset). */
    static Path data() {
        String o = System.getProperty("realms.data");
        if (o != null && !o.isBlank()) return Paths.get(o);
        try {
            Path jar = Paths.get(Dirs.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path base = Files.isRegularFile(jar) ? jar.getParent().getParent() : jar.getParent();
            return base.resolve("data");
        } catch (Exception e) {
            return Paths.get("data");
        }
    }

    /** Bundled web assets (iD, Leaflet, tagging schema). */
    static Path web() {
        String o = System.getProperty("realms.web");
        if (o != null && !o.isBlank()) return Paths.get(o);
        try {
            Path jar = Paths.get(Dirs.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path base = Files.isRegularFile(jar) ? jar.getParent().getParent() : jar.getParent();
            return base.resolve("web");
        } catch (Exception e) {
            return Paths.get("web");
        }
    }
}
