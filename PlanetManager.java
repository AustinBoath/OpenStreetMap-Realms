package realms;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.zip.*;

/** Create / duplicate / rename / delete / backup / restore planets on disk. Never touches a running planet. */
final class PlanetManager {
    private final Path root;

    PlanetManager() { this(Dirs.planets()); }

    final WorldLibrary worlds;
    PlanetManager(Path root) { this(root,root.equals(Dirs.planets())?MinecraftSetup.defaultGame().resolve("saves"):root.resolveSibling("saves")); }
    PlanetManager(Path root,Path saves){this.root=root;worlds=new WorldLibrary(saves,root.resolveSibling("launcher-order"));}

    Path dir(String id) { return worlds.paths.getOrDefault(id,root.resolve(id)); }

    List<PlanetMeta> list() {
        List<PlanetMeta> out = new ArrayList<>();
        try {
            Files.createDirectories(root);
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(root)) {
                for (Path d : ds) {
                    if (Files.isRegularFile(d.resolve("planet.json"))) {
                        try { out.add(PlanetMeta.load(d)); } catch (Exception e) { System.err.println("Skipping unreadable planet " + d + ": " + e); }
                    }
                }
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
        try{out.addAll(worlds.discover());}catch(IOException e){System.err.println(e);}
        worlds.sort(out);
        return out;
    }

    PlanetMeta get(String id) throws IOException { PlanetMeta p=PlanetMeta.load(dir(id));p.id=id;return p; }

    /**
     * Prepares a planet for opening with this engine: refuses planets from a newer format, and when the planet was last
     * opened by a different engine version it first makes a backup ("before-engine-X") and then records the new version.
     */
    PlanetMeta prepareToOpen(String id) throws IOException {
        PlanetMeta m = get(id);
        if (m.format > Version.FORMAT) throw new IOException("This planet was made by a newer version of " + Version.NAME + " (planet format " + m.format + "). Update the application to open it.");
        if (!m.engineVersion.equals(Version.ENGINE) || (m.minecraft() && !m.shoreBackup)) {
            backup(id, m.minecraft() && !m.shoreBackup ? "before-coastlines" : "before-engine-" + Version.ENGINE);
            m.shoreBackup=m.minecraft();
            m.engineVersion = Version.ENGINE;
            m.save(dir(id));
        }
        return m;
    }

    static String slug(String name) {
        String s = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        return s.isEmpty() ? "planet" : s;
    }

    String uniqueId(String base) {
        String id = base;
        for (int n = 2; Files.exists(root.resolve(id)); n++) id = base + "-" + n;
        return id;
    }

    int freePort() {
        Set<Integer> used = new HashSet<>();
        for (PlanetMeta p : list()) used.add(p.port);
        int p = 2014;
        while (used.contains(p)) p++;
        return p;
    }

    /** Creates the planet folder, its database and its administrator account. */
    PlanetMeta create(String name, String type, String adminUser, String adminPass) throws Exception { return create(name, type, adminUser, adminPass, null); }

    PlanetMeta create(String name, String type, String adminUser, String adminPass, EarthImporter.Progress progress) throws Exception {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Give the planet a name.");
        if (!type.matches("BACKUP_(OGF|OSM)_[1-9][0-9]{0,10}") && !type.equals("MINECRAFT") && !type.equals("SANDBOX") && !type.equals("ENDLESS_OCEAN") && !(type.equals("EARTH") || type.equals("concept")) && !type.matches("RANDOM_CONTINENTAL_[4-8](_[0-9]{2,3})?|RANDOM_COUNTRY_[0-9]{1,6}(_-?[0-9]{1,2}(_[0-3]_-?[0-9]{1,19})?)?"))
            throw new IllegalArgumentException("Planet type " + type + " is not available yet.");
        if ((type.equals("EARTH") || type.equals("concept")) && !EarthImporter.available(Dirs.data().resolve("earth")))
            throw new IllegalArgumentException("The Earth data files are missing from " + Dirs.data().resolve("earth") + ".");
        Accounts.validateNewAccount(adminUser, adminPass);
        PlanetMeta p = new PlanetMeta();
        p.name = name.trim();
        p.accessMode = "OPEN"; p.registration = "OPEN"; p.autoLogin = true;
        p.type = type;
        p.shoreBackup=p.minecraft();
        if (p.minecraft()) p.zoom=16;
        p.id = uniqueId(slug(p.name));
        p.port = freePort();
        p.seed = new Random().nextLong();
        if (type.startsWith("RANDOM_COUNTRY_")) { String[] parts=type.split("_"); if(parts.length==6) p.seed=Long.parseLong(parts[5]); double area=Double.parseDouble(parts[2]); p.lat=parts.length>3?Double.parseDouble(parts[3]):0; p.lon=0; if(area<10||area>268000||Math.abs(p.lat)>65)throw new IllegalArgumentException("Invalid country settings"); p.zoom=(int)Math.max(5,Math.min(15,Math.round(16-Math.log(area)/Math.log(4)))); }
        if (type.startsWith("RANDOM_CONTINENTAL_")) { p.zoom = 2; }
        if ((type.equals("EARTH") || type.equals("concept"))) { p.lat = 20; p.lon = 10; p.zoom = 2; }
        Path d = dir(p.id);
        Files.createDirectories(d.resolve("db"));
        Files.createDirectories(d.resolve("tilecache"));
        Files.createDirectories(d.resolve("backups"));
        Files.createDirectories(d.resolve("logs"));
        p.save(d);
        try {
            try (GeoDb db = new GeoDb(d.resolve("db"))) {
                Accounts.User admin = new Accounts(db).create(adminUser.trim(), adminPass, "admin");
                if (type.startsWith("BACKUP_")) TerritoryBackup.load(db,admin.id(),p,d,progress);
                if (type.startsWith("RANDOM_")) RandomWorld.load(db, admin.id(), p.seed, type, progress);
                if ((type.equals("EARTH") || type.equals("concept"))) EarthImporter.load(db, admin.id(), Dirs.data().resolve("earth"), progress);
            }
        } catch (Exception e) {
            deleteTree(d);          // never leave a half-made planet behind
            throw e;
        }
        if(type.startsWith("BACKUP_"))backup(p.id,"original-territory");
        return p;
    }

    PlanetMeta rename(String id, String newName) throws IOException {
        if (newName == null || newName.isBlank()) throw new IllegalArgumentException("Name can't be empty.");
        PlanetMeta p = get(id);
        p.name = newName.trim();
        p.save(dir(id));
        return p;
    }

    PlanetMeta duplicate(String id) throws IOException {
        PlanetMeta p = get(id);
        String newId = uniqueId(slug("copy of " + p.name));
        copyTree(dir(id), dir(newId), "tilecache", "backups", "logs");
        Files.createDirectories(dir(newId).resolve("tilecache"));
        Files.createDirectories(dir(newId).resolve("backups"));
        Files.createDirectories(dir(newId).resolve("logs"));
        PlanetMeta c = PlanetMeta.load(dir(newId));
        c.name = "Copy of " + p.name;
        c.port = freePort();
        c.created = System.currentTimeMillis() / 1000;
        c.save(dir(newId));
        return c;
    }

    void delete(String id) throws IOException { deleteTree(dir(id)); }

    /** Snapshot of the planet (database + config) as a zip in the planet's backups folder. */
    Path backup(String id, String label) throws IOException {
        Path d = dir(id);
        Files.createDirectories(d.resolve("backups"));
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        String clean = (label == null || label.isBlank()) ? "" : "-" + slug(label);
        Path zip = d.resolve("backups").resolve(stamp + clean + ".zip");
        Path part=Files.createTempFile(d.resolve("backups"),"snapshot-",".part");
        try {
            try (ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(part)))) {
                Files.walkFileTree(d, new SimpleFileVisitor<>() {
                    @Override public FileVisitResult preVisitDirectory(Path dd, BasicFileAttributes a) {
                        String rel = d.relativize(dd).toString();
                        return rel.equals("backups") || rel.equals("tilecache") || rel.equals("logs") ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                        if (f.getFileName().toString().endsWith(".lock.db")) return FileVisitResult.CONTINUE;
                        z.putNextEntry(new ZipEntry(d.relativize(f).toString().replace('\\', '/')));
                        Files.copy(f, z);
                        z.closeEntry();
                        return FileVisitResult.CONTINUE;
                    }
                });
            }
            if(Files.exists(zip))zip=d.resolve("backups").resolve(stamp+clean+"-"+UUID.randomUUID()+".zip");
            return Files.move(part,zip);
        } finally { Files.deleteIfExists(part); }
    }

    List<Path> backups(String id) throws IOException {
        Path b = dir(id).resolve("backups");
        if (!Files.isDirectory(b)) return List.of();
        try (var s = Files.list(b)) {
            List<Path> l = new ArrayList<>(s.filter(f -> f.toString().endsWith(".zip")).toList());
            l.sort(Comparator.reverseOrder());
            return l;
        }
    }

    /** Replaces the planet's data with a snapshot. The current data is first saved as a safety backup. */
    void restore(String id, Path zip) throws IOException {
        Path d = dir(id);
        backup(id, "before-restore");
        deleteTree(d.resolve("db"));
        deleteTree(d.resolve("survey"));
        deleteTree(d.resolve("tilecache"));
        Files.createDirectories(d.resolve("tilecache"));
        try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(Files.newInputStream(zip)))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                Path target = d.resolve(e.getName()).normalize();
                if (!target.startsWith(d)) throw new IOException("Unsafe path in backup: " + e.getName());
                if (e.isDirectory()) { Files.createDirectories(target); continue; }
                Files.createDirectories(target.getParent());
                Files.copy(z, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        PlanetMeta p = PlanetMeta.load(d);   // keep the port from this machine if the zip came from elsewhere
        p.save(d);
    }

    /** Erases map data and returns the planet to its starting configuration (accounts are kept). */
    void resetMap(String id) throws Exception {
        Path d = dir(id);
        backup(id, "before-reset");
        try (GeoDb db = new GeoDb(d.resolve("db"))) { db.eraseMapData(); }
        deleteTree(d.resolve("survey"));
        deleteTree(d.resolve("tilecache"));
        Files.createDirectories(d.resolve("tilecache"));
    }

    static long sizeOf(Path d) {
        long[] t = {0};
        try {
            Files.walkFileTree(d, new SimpleFileVisitor<>() {
                @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) { t[0] += a.size(); return FileVisitResult.CONTINUE; }
            });
        } catch (IOException ignored) {}
        return t[0];
    }

    static void copyTree(Path src, Path dst, String... skipTop) throws IOException {
        Set<String> skip = new HashSet<>(Arrays.asList(skipTop));
        Files.walkFileTree(src, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                Path rel = src.relativize(d);
                if (rel.getNameCount() == 1 && skip.contains(rel.toString())) return FileVisitResult.SKIP_SUBTREE;
                Files.createDirectories(dst.resolve(rel.toString()));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                if (f.getFileName().toString().endsWith(".lock.db")) return FileVisitResult.CONTINUE;
                Files.copy(f, dst.resolve(src.relativize(f).toString()), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) return;
        Files.walkFileTree(p, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException { Files.delete(f); return FileVisitResult.CONTINUE; }
            @Override public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException { Files.delete(d); return FileVisitResult.CONTINUE; }
        });
    }
}
