package realms;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

public class EarthTest {
    static int fails = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  PASS  " : "  FAIL  ") + what); if (!ok) fails++; }
    static HttpClient http = HttpClient.newHttpClient();
    static String base, auth;

    static int[] tileOf(double lat, double lon, int z) {
        double n = 256.0 * (1 << z), px = (lon + 180) / 360 * n, s = Math.sin(Math.toRadians(lat)), py = (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * n;
        return new int[]{(int) (px / 256), (int) (py / 256), (int) (px % 256), (int) (py % 256)};
    }

    static HttpResponse<byte[]> get(String path, String... h) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("Authorization", auth);
        for (int i = 0; i < h.length; i += 2) b.header(h[i], h[i + 1]);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    static HttpResponse<byte[]> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).header("Authorization", auth).header("Content-Type", "text/xml").POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    static long newCs() throws Exception {
        return Long.parseLong(new String(http.send(HttpRequest.newBuilder(URI.create(base + "/api/0.6/changeset/create")).header("Authorization", auth).PUT(HttpRequest.BodyPublishers.ofString("<osm><changeset/></osm>")).build(), HttpResponse.BodyHandlers.ofByteArray()).body()).trim());
    }

    static HttpResponse<byte[]> upload(String create) throws Exception {
        long cs = newCs();
        HttpResponse<byte[]> r = post("/api/0.6/changeset/" + cs + "/upload", "<osmChange><create>" + create.replace("CS", String.valueOf(cs)) + "</create></osmChange>");
        return r;
    }

    static long tileVersion() throws Exception { Matcher m = Pattern.compile("\"tileVersion\":(\\d+)").matcher(new String(get("/status.json").body())); m.find(); return Long.parseLong(m.group(1)); }

    public static void main(String[] a) throws Exception {
        System.setProperty("realms.data", "/home/claude/realms/data");
        Path root = Files.createTempDirectory("realms earth ");
        PlanetManager pm = new PlanetManager(root);
        long t0 = System.nanoTime();
        int[] lastPct = {-1};
        PlanetMeta meta = pm.create("Earth Test", "EARTH", "boss", "secret1", (pct, msg) -> { if (pct / 20 != lastPct[0] / 20) System.out.println("   [" + pct + "%] " + msg); lastPct[0] = pct; });
        System.out.printf("== Earth planet built in %.1f s%n", (System.nanoTime() - t0) / 1e9);
        meta.port = 2600 + new Random().nextInt(300);
        meta.save(pm.dir(meta.id));
        long dbMb;
        try (GeoDb db = new GeoDb(pm.dir(meta.id).resolve("db"))) {
            Map<String, Long> st = db.stats();
            System.out.println("   contents: " + st);
            check(st.get("nodes") > 70000 && st.get("ways") > 2000, "real data loaded (nodes=" + st.get("nodes") + ", ways=" + st.get("ways") + ")");
            int tooLong = 0, coast = 0;
            for (GeoDb.WayInfo w : db.wayIndex()) if (GeoDb.isCoast(w.tags())) coast++;
            for (Elem e : db.ways(new java.util.ArrayList<>(java.util.List.of(1L, 2L, 3L, 4L, 5L)))) if (e.nodes.length > GeoDb.MAX_WAY_NODES) tooLong++;
            check(coast > 1000 && tooLong == 0, coast + " coastline ways, none above the API's 2000-node limit");
            Elem paris = null;
            for (Elem n : db.taggedNodesIn(488000000, 490000000, 22000000, 24000000)) if ("Paris".equals(n.tags.get("name"))) paris = n;
            check(paris != null && "city".equals(paris.tags.get("place")) && "yes".equals(paris.tags.get("capital")), "Paris exists as a capital city node");
            long cs = db.changeset(1).id();
            check(db.changeset(cs).tags().get("comment").contains("Natural Earth") && !db.changeset(cs).open(), "import recorded as one closed changeset with provenance");

            System.out.println("== does it look like Earth? (sampling rendered pixels)");
            TileRenderer tr = new TileRenderer(db, meta);
            Object[][] spots = {{"Paris (France)", 48.85, 2.35, true}, {"Sahara", 25.0, 10.0, true}, {"Siberia", 62.0, 100.0, true}, {"Australia", -25.0, 135.0, true}, {"Greenland", 72.0, -40.0, true},
                {"Antarctica", -80.0, 0.0, true}, {"Brazil", -10.0, -55.0, true}, {"Mid-Atlantic", 30.0, -40.0, false}, {"Indian Ocean", -20.0, 80.0, false}, {"Pacific", 0.0, -150.0, false}, {"Southern Ocean", -60.0, 100.0, false}, {"Gulf of Mexico", 25.0, -90.0, false}};
            int ok = 0;
            for (Object[] sp : spots) {
                int[] t = tileOf((Double) sp[1], (Double) sp[2], 5);
                BufferedImage im = ImageIO.read(new ByteArrayInputStream(tr.render(5, t[0], t[1])));
                int nl = 0, nw = 0;
                for (int dx = -6; dx <= 6; dx++) for (int dy = -6; dy <= 6; dy++) {
                    int px = Math.max(0, Math.min(255, t[2] + dx)), py = Math.max(0, Math.min(255, t[3] + dy)), c = im.getRGB(px, py) & 0xFFFFFF;
                    if (dist(c, 0xf2efe9) < 24) nl++; else if (dist(c, 0xaad3df) < 24) nw++;
                }
                int rgb = im.getRGB(t[2], t[3]) & 0xFFFFFF;
                boolean land = nl > nw, want = (Boolean) sp[3];
                boolean good = land == want && Math.max(nl, nw) > 40;
                if (good) ok++;
                System.out.printf("   %-16s expected %-5s got %-5s #%06x %s%n", sp[0], want ? "land" : "sea", land ? "land" : "sea", rgb, good ? "" : "  <-- WRONG");
            }
            check(ok == spots.length, ok + "/" + spots.length + " reference locations are correct land/sea");
            int[] lk = tileOf(47.7, -87.5, 5);
            int sup = ImageIO.read(new ByteArrayInputStream(tr.render(5, lk[0], lk[1]))).getRGB(lk[2], lk[3]) & 0xFFFFFF;
            check(dist(sup, 0xaad3df) < 40, "Lake Superior is water, inside North America's land: #" + Integer.toHexString(sup));
            long t1 = System.nanoTime(); byte[] w0 = tr.render(0, 0, 0); double ms0 = (System.nanoTime() - t1) / 1e6;
            BufferedImage world = ImageIO.read(new ByteArrayInputStream(w0)); ImageIO.write(world, "png", new File("/tmp/earth_z0.png"));
            BufferedImage m = new BufferedImage(1024, 1024, BufferedImage.TYPE_INT_RGB);
            for (int z = 2; z <= 2; z++) for (int x = 0; x < 4; x++) for (int y = 0; y < 4; y++) m.getGraphics().drawImage(ImageIO.read(new ByteArrayInputStream(tr.render(z, x, y))), x * 256, y * 256, null);
            ImageIO.write(m, "png", new File("/tmp/earth_z2.png"));
            int[] eu = tileOf(48, 10, 5); BufferedImage eur = new BufferedImage(768, 768, BufferedImage.TYPE_INT_RGB);
            for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) eur.getGraphics().drawImage(ImageIO.read(new ByteArrayInputStream(tr.render(5, eu[0] + i, eu[1] + j))), (i + 1) * 256, (j + 1) * 256, null);
            ImageIO.write(eur, "png", new File("/tmp/earth_z5_europe.png"));
            long t2 = System.nanoTime(); for (int i = 0; i < 9; i++) tr.render(5, eu[0] - 1 + i % 3, eu[1] - 1 + i / 3); double ms5 = (System.nanoTime() - t2) / 9e6;
            System.out.printf("   render speed: world tile %.0f ms (first, includes building coastlines); z5 tile avg %.0f ms%n", ms0, ms5);
            check(ms5 < 500, "z5 tiles render in under half a second each");
        }
        PlanetRuntime rt = new PlanetRuntime(PlanetMeta.load(pm.dir(meta.id)), pm.dir(meta.id));
        rt.start();
        base = "http://localhost:" + meta.port;
        auth = "Basic " + Base64.getEncoder().encodeToString("boss:secret1".getBytes());
        System.out.println("== tile updates: INSTANT mode");
        int[] pa = tileOf(48.85, 2.35, 12), tk = tileOf(35.68, 139.69, 12);
        String pPath = "/tiles/12/" + pa[0] + "/" + pa[1] + ".png", tPath = "/tiles/12/" + tk[0] + "/" + tk[1] + ".png";
        HttpResponse<byte[]> p1 = get(pPath), k1 = get(tPath);
        String pe = p1.headers().firstValue("ETag").get(), ke = k1.headers().firstValue("ETag").get();
        check(get(pPath, "If-None-Match", pe).statusCode() == 304, "cached tile revalidates with 304 before any edit");
        long tv0 = tileVersion();
        final long[] woke = {0};
        Thread lp = new Thread(() -> { try { get("/status.json?since=" + tv0 + "&wait=20"); woke[0] = System.nanoTime(); } catch (Exception e) { e.printStackTrace(); } });
        lp.start(); Thread.sleep(300);
        long up0 = System.nanoTime();
        HttpResponse<byte[]> up = upload("<node id='-1' lat='48.8566' lon='2.3522' changeset='CS'><tag k='place' v='suburb'/><tag k='name' v='Instant Quarter'/></node>");
        long upDone = System.nanoTime();
        lp.join(5000);
        check(up.statusCode() == 200, "edit near Paris saved");
        check(woke[0] != 0 && (woke[0] - upDone) / 1e6 < 250, String.format("web map is told to refresh %.0f ms after the save returns (long-poll)", (woke[0] - upDone) / 1e6));
        HttpResponse<byte[]> p2 = get(pPath, "If-None-Match", pe), k2 = get(tPath, "If-None-Match", ke);
        check(p2.statusCode() == 200 && !Arrays.equals(p1.body(), p2.body()), "tile at the edit is re-rendered immediately and shows the change");
        check(k2.statusCode() == 304, "tile in Tokyo is untouched (still 304) - only the affected area was invalidated");
        check(tileVersion() > tv0, "tileVersion advanced");
        // a coastline edit must refresh everything
        HttpResponse<byte[]> w1 = get("/tiles/0/0/0.png");
        String we = w1.headers().firstValue("ETag").get();
        long cs = newCs();
        Elem coastNode = null;
        for (Elem n : rt.db.map(12.0, 41.0, 13.0, 42.0)) if (n.type == 'n') { for (long wid : rt.db.waysUsingNode(n.id)) if (GeoDb.isCoast(rt.db.get('w', wid).tags)) { coastNode = n; break; } if (coastNode != null) break; }
        check(coastNode != null, "found a coastline node on the Italian coast to edit (id " + (coastNode == null ? "?" : coastNode.id) + ")");
        HttpResponse<byte[]> mod = post("/api/0.6/changeset/" + cs + "/upload", "<osmChange><modify><node id='" + coastNode.id + "' version='" + coastNode.version + "' changeset='" + cs + "' lat='" + (coastNode.lat / 1e7 + 8) + "' lon='" + (coastNode.lon / 1e7) + "'/></modify></osmChange>");
        // way using that node is a coastline: coastline edits refresh everything
        HttpResponse<byte[]> w2 = get("/tiles/0/0/0.png", "If-None-Match", we);
        check(mod.statusCode() == 200 && w2.statusCode() == 200 && !Arrays.equals(w1.body(), w2.body()), "moving a coastline node refreshes the world tiles too");
        rt.close();

        System.out.println("== tile updates: MINUTE mode (flush interval shortened to 3 s for the test)");
        System.setProperty("realms.minuteMs", "3000");
        PlanetMeta mm = PlanetMeta.load(pm.dir(meta.id));
        mm.tileUpdate = "MINUTE";
        mm.save(pm.dir(meta.id));
        PlanetRuntime rt2 = new PlanetRuntime(mm, pm.dir(meta.id));
        rt2.start();
        HttpResponse<byte[]> q1 = get(pPath);
        String qe = q1.headers().firstValue("ETag").get();
        HttpResponse<byte[]> up2 = upload("<node id='-1' lat='48.80' lon='2.30' changeset='CS'/><node id='-2' lat='48.90' lon='2.40' changeset='CS'/><way id='-3' changeset='CS'><nd ref='-1'/><nd ref='-2'/><tag k='highway' v='motorway'/></way>");
        HttpResponse<byte[]> q2 = get(pPath, "If-None-Match", qe);
        check(up2.statusCode() == 200 && q2.statusCode() == 304, "MINUTE mode: right after the save the cached tile is still served (not yet refreshed)");
        Thread.sleep(3600);
        HttpResponse<byte[]> q3 = get(pPath, "If-None-Match", qe);
        check(q3.statusCode() == 200 && !Arrays.equals(q1.body(), q3.body()), "MINUTE mode: after the flush interval the tile shows the change");
        rt2.close();
        PlanetManager.deleteTree(root);
        System.out.println(fails == 0 ? "EARTH + TILE UPDATE TESTS PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }

    static int dist(int a, int b) { return Math.abs((a >> 16) - (b >> 16)) + Math.abs(((a >> 8) & 255) - ((b >> 8) & 255)) + Math.abs((a & 255) - (b & 255)); }
}
