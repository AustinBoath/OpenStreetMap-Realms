package realms;

import java.nio.file.*;
import java.util.*;

public class DbTest {
    static int fails = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  PASS  " : "  FAIL  ") + what); if (!ok) fails++; }
    static String expectErr(Runnable r) { try { r.run(); return null; } catch (ApiError e) { return e.status + " " + e.getMessage(); } }

    public static void main(String[] a) throws Exception {
        Path root = Files.createTempDirectory("realms test ");   // note the space
        PlanetManager pm = new PlanetManager(root);
        PlanetMeta p = pm.create("Test World", "SANDBOX", "boss", "secret1");
        check(Files.exists(pm.dir(p.id).resolve("planet.json")), "planet folder created: " + p.id);
        long cs;
        try (GeoDb db = new GeoDb(pm.dir(p.id).resolve("db"))) {
            Accounts acc = new Accounts(db);
            check(acc.authenticate("boss", "secret1") != null, "admin can log in");
            check(acc.authenticate("boss", "wrong") == null, "wrong password rejected");
            long uid = acc.authenticate("boss", "secret1").id();
            cs = db.createChangeset(uid, Map.of("comment", "first"));
            String xml = "<osmChange version='0.6'><create>"
                + "<node id='-1' lat='10.0' lon='20.0' changeset='" + cs + "' version='0'/>"
                + "<node id='-2' lat='10.001' lon='20.001' changeset='" + cs + "' version='0'/>"
                + "<node id='-3' lat='10.002' lon='20.0' changeset='" + cs + "'><tag k='amenity' v='cafe'/></node>"
                + "<way id='-4' changeset='" + cs + "'><nd ref='-1'/><nd ref='-2'/><tag k='highway' v='residential'/><tag k='name' v='Test Rd'/></way>"
                + "</create></osmChange>";
            List<GeoDb.DiffEntry> r = db.upload(cs, uid, xml);
            check(r.size() == 4 && r.get(3).newId() == 1 && r.get(0).newId() == 1, "diff result ids: " + r);
            List<Elem> m = db.map(19.99, 9.99, 20.01, 10.01);
            check(m.size() == 4, "map returns 3 nodes + 1 way: " + m.size());
            check(db.get('w', 1).nodes.length == 2, "way has 2 nodes");
            GeoDb.WayInfo wi = db.wayIndex().get(0);
            check(wi.minLat() == 100000000 && wi.maxLon() == 200010000, "way bbox computed");
            // conflict + precondition
            String e1 = expectErr(() -> { try { db.upload(cs, uid, "<osmChange><modify><node id='1' version='7' lat='1' lon='1' changeset='" + cs + "'/></modify></osmChange>"); } catch (java.sql.SQLException x) { throw new RuntimeException(x); } });
            check(e1 != null && e1.startsWith("409"), "version mismatch -> " + e1);
            String e2 = expectErr(() -> { try { db.upload(cs, uid, "<osmChange><delete><node id='1' version='1' changeset='" + cs + "'/></delete></osmChange>"); } catch (java.sql.SQLException x) { throw new RuntimeException(x); } });
            check(e2 != null && e2.startsWith("412"), "delete node in use -> " + e2);
            check(db.get('n', 1).version == 1, "failed upload rolled back");
            // move node -> bbox updates; delete way then its node
            db.upload(cs, uid, "<osmChange><modify><node id='2' version='1' lat='10.5' lon='20.5' changeset='" + cs + "'/></modify></osmChange>");
            check(db.wayIndex().get(0).maxLat() == 105000000, "moving a node updates the way bbox");
            db.upload(cs, uid, "<osmChange><delete if-unused='true'><node id='1' version='1' changeset='" + cs + "'/></delete></osmChange>");
            check(db.get('n', 1).visible, "if-unused delete skipped (node still in way)");
            db.upload(cs, uid, "<osmChange><delete><way id='1' version='1' changeset='" + cs + "'/><node id='1' version='1' changeset='" + cs + "'/></delete></osmChange>");
            check(!db.get('w', 1).visible && !db.get('n', 1).visible, "delete way + node in one upload (ordering handled)");
            check(db.history('n', 1).size() == 2 && !db.history('n', 1).get(1).visible, "history kept: " + db.history('n', 1).size() + " versions");
            db.closeChangeset(cs, uid);
            check(expectErr(() -> { try { db.upload(cs, uid, "<osmChange/>"); } catch (java.sql.SQLException x) { throw new RuntimeException(x); } }) != null, "closed changeset refuses uploads");
            // relation
            long cs2 = db.createChangeset(uid, Map.of());
            db.upload(cs2, uid, "<osmChange><create><relation id='-1' changeset='" + cs2 + "'><member type='node' ref='3' role='x'/><tag k='type' v='site'/></relation></create></osmChange>");
            check(db.get('r', 1).members.size() == 1, "relation created with member");
            check(db.map(19.99, 9.99, 20.01, 10.01).stream().anyMatch(x -> x.type == 'r'), "map includes relation referencing a node in bbox");
        }
        // reopen: everything persists
        try (GeoDb db = new GeoDb(pm.dir(p.id).resolve("db"))) {
            check(db.get('n', 3) != null && db.get('n', 3).tags.get("amenity").equals("cafe"), "node persisted after close/reopen");
            check(db.get('w', 1) != null && !db.get('w', 1).visible, "deleted way persisted");
            check(db.dataVersion.get() > 0, "data version persisted: " + db.dataVersion.get());
            long c3 = db.createChangeset(1, Map.of());
            db.upload(c3, 1, "<osmChange><create><node id='-1' lat='1' lon='1' changeset='" + c3 + "'/></create></osmChange>");
            check(db.get('n', 4) != null, "ids continue after reopen (new node id=4)");
        }
        PlanetMeta d = pm.duplicate(p.id);
        check(Files.exists(pm.dir(d.id).resolve("db")), "duplicate copied: " + d.id);
        Path bk = pm.backup(p.id, "snap");
        check(Files.size(bk) > 0, "backup written: " + bk.getFileName());
        pm.resetMap(p.id);
        try (GeoDb db = new GeoDb(pm.dir(p.id).resolve("db"))) {
            check(db.stats().get("nodes") == 0 && db.stats().get("users") == 1, "reset erased map, kept the admin account");
        }
        pm.restore(p.id, bk);
        try (GeoDb db = new GeoDb(pm.dir(p.id).resolve("db"))) { check(db.stats().get("nodes") == 3, "restore brought the data back (" + db.stats() + ")"); }
        pm.delete(d.id);
        check(!Files.exists(pm.dir(d.id)), "delete removed the planet");
        // engine upgrade path: a planet last opened by 1.2.0 is backed up, then stamped with this engine version
        PlanetMeta old = pm.get(p.id); old.engineVersion = "1.2.0"; old.save(pm.dir(p.id));
        int before = pm.backups(p.id).size();
        PlanetMeta up = pm.prepareToOpen(p.id);
        check(up.engineVersion.equals(Version.ENGINE) && pm.get(p.id).engineVersion.equals(Version.ENGINE), "upgrade: planet stamped with engine " + Version.ENGINE);
        check(pm.backups(p.id).size() == before + 1 && pm.backups(p.id).stream().anyMatch(b -> b.getFileName().toString().contains("before-engine-" + Version.ENGINE.replace(".", "-"))), "upgrade: automatic 'before-engine' backup was made first");
        int again = pm.backups(p.id).size(); pm.prepareToOpen(p.id);
        check(pm.backups(p.id).size() == again, "no extra backup when the engine version is unchanged");
        PlanetMeta fut = pm.get(p.id); fut.format = 99; fut.save(pm.dir(p.id));
        String refused = null; try { pm.prepareToOpen(p.id); } catch (java.io.IOException e) { refused = e.getMessage(); }
        check(refused != null && refused.contains("newer version"), "planet from a newer format is refused: " + refused);
        System.out.println(fails == 0 ? "ALL DB TESTS PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
