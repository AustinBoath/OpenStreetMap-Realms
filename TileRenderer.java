package realms;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.sql.SQLException;
import java.util.*;
import java.util.List;

/**
 * Renders 256px raster tiles straight from the planet database (no import step).
 * Colours and rules follow OpenStreetMap Carto's look; this is a Java2D implementation,
 * not Carto/Mapnik itself.
 */
final class TileRenderer {
    static final int T = 256, PAD = 96;
    static final Color LAND = c("#f2efe9"), OCEAN = c("#aad3df"), WATER = c("#aad3df");

    private final GeoDb db;
    private final boolean oceanWorld;
    private volatile Snap snap;
    private final Object snapLock = new Object();

    TileRenderer(GeoDb db, PlanetMeta meta) { this.db = db; this.oceanWorld = meta.isOceanWorld(); }

    static Color c(String h) { return Color.decode(h); }

    // ------------------------------------------------------------------ style tables
    private record Area(String key, Set<String> vals, int order, Color fill, Color outline, int minZ) {}
    private record Road(int minZ, double base, double max, Color fill, Color casing, int order) {}

    private static Area a(String k, String[] v, int o, String f, String ol, int z) {
        return new Area(k, v == null ? null : new HashSet<>(Arrays.asList(v)), o, c(f), ol == null ? null : c(ol), z);
    }

    private static final List<Area> AREAS = List.of(
        a("building", null, 80, "#d9d0c9", "#c4b5aa", 14),
        a("natural", new String[]{"water", "bay", "strait"}, 40, "#aad3df", null, 0),
        a("waterway", new String[]{"riverbank", "dock"}, 40, "#aad3df", null, 0),
        a("landuse", new String[]{"reservoir", "basin"}, 40, "#aad3df", null, 0),
        a("natural", new String[]{"wood"}, 20, "#add19e", null, 0),
        a("landuse", new String[]{"forest"}, 20, "#add19e", null, 0),
        a("natural", new String[]{"scrub", "heath", "grassland", "fell", "moor"}, 19, "#c8d7ab", null, 0),
        a("natural", new String[]{"wetland", "marsh"}, 21, "#aed7c0", null, 0),
        a("natural", new String[]{"beach", "sand"}, 19, "#f5e9c6", null, 0),
        a("natural", new String[]{"bare_rock", "scree", "shingle", "rock"}, 19, "#eee5dc", null, 0),
        a("natural", new String[]{"glacier"}, 19, "#ddecec", null, 0),
        a("natural", new String[]{"mud"}, 19, "#e6dcd1", null, 0),
        a("leisure", new String[]{"park", "garden", "common", "playground", "recreation_ground"}, 18, "#c8facc", null, 0),
        a("leisure", new String[]{"pitch", "sports_centre", "stadium", "track"}, 24, "#aae0cb", "#88b5a3", 13),
        a("leisure", new String[]{"golf_course"}, 18, "#def6c0", null, 0),
        a("landuse", new String[]{"grass", "meadow", "village_green", "recreation_ground", "orchard", "vineyard", "plant_nursery", "allotments"}, 18, "#cdebb0", null, 0),
        a("landuse", new String[]{"farmland", "farmyard"}, 17, "#eef0d5", null, 0),
        a("landuse", new String[]{"residential"}, 16, "#e0dfdf", null, 0),
        a("landuse", new String[]{"commercial"}, 16, "#f2dad9", null, 0),
        a("landuse", new String[]{"retail"}, 16, "#ffd6d1", null, 0),
        a("landuse", new String[]{"industrial", "railway"}, 16, "#ebdbe8", null, 0),
        a("landuse", new String[]{"cemetery", "grave_yard"}, 18, "#aacbaf", null, 0),
        a("landuse", new String[]{"military"}, 16, "#f3a9a9", null, 0),
        a("landuse", new String[]{"quarry"}, 16, "#c5c3c3", null, 0),
        a("landuse", new String[]{"construction", "brownfield", "greenfield"}, 16, "#c7c7b4", null, 0),
        a("landuse", null, 15, "#e9e9e0", null, 0),
        a("amenity", new String[]{"parking"}, 30, "#eeeeee", "#dddddd", 15),
        a("amenity", new String[]{"school", "university", "college", "kindergarten", "hospital"}, 25, "#f0f0d8", "#dfdfb0", 14),
        a("aeroway", new String[]{"aerodrome"}, 22, "#e9e7e2", null, 0),
        a("highway", new String[]{"pedestrian", "footway"}, 35, "#ededed", "#bbbbbb", 14));

    private static Road r(int z, double b, double m, String f, String cs, int o) { return new Road(z, b, m, c(f), cs == null ? null : c(cs), o); }

    private static final Map<String, Road> HIGHWAYS = new HashMap<>();
    static {
        HIGHWAYS.put("motorway", r(5, 1.6, 18, "#e892a2", "#dc2a67", 60));
        HIGHWAYS.put("motorway_link", r(11, 1.2, 9, "#e892a2", "#dc2a67", 59));
        HIGHWAYS.put("trunk", r(6, 1.5, 17, "#f9b29c", "#c84e2f", 58));
        HIGHWAYS.put("trunk_link", r(11, 1.2, 9, "#f9b29c", "#c84e2f", 57));
        HIGHWAYS.put("primary", r(7, 1.5, 16, "#fcd6a4", "#a06b00", 56));
        HIGHWAYS.put("primary_link", r(11, 1.2, 9, "#fcd6a4", "#a06b00", 55));
        HIGHWAYS.put("secondary", r(9, 1.5, 15, "#f7fabf", "#707d05", 54));
        HIGHWAYS.put("secondary_link", r(12, 1.2, 9, "#f7fabf", "#707d05", 53));
        HIGHWAYS.put("tertiary", r(11, 1.8, 14, "#ffffff", "#8f8f8f", 52));
        HIGHWAYS.put("tertiary_link", r(13, 1.2, 8, "#ffffff", "#8f8f8f", 51));
        HIGHWAYS.put("unclassified", r(12, 1.8, 13, "#ffffff", "#999999", 50));
        HIGHWAYS.put("residential", r(13, 2.0, 13, "#ffffff", "#999999", 49));
        HIGHWAYS.put("living_street", r(14, 2.0, 11, "#ededed", "#bbbbbb", 48));
        HIGHWAYS.put("service", r(15, 1.6, 8, "#ffffff", "#999999", 47));
        HIGHWAYS.put("pedestrian", r(14, 2.0, 10, "#dddde8", "#999999", 46));
        HIGHWAYS.put("track", r(13, 1.3, 3, "#996600", null, 40));
        HIGHWAYS.put("path", r(14, 1.2, 2.5, "#b86a60", null, 39));
        HIGHWAYS.put("footway", r(14, 1.2, 2.5, "#b86a60", null, 39));
        HIGHWAYS.put("cycleway", r(14, 1.2, 2.5, "#3a3aee", null, 39));
        HIGHWAYS.put("bridleway", r(14, 1.2, 2.5, "#2f8a2f", null, 39));
        HIGHWAYS.put("steps", r(15, 1.5, 3, "#f08080", null, 38));
    }

    private static final Map<String, float[]> DASH = Map.of("track", new float[]{6, 4}, "path", new float[]{4, 3}, "footway", new float[]{3, 3},
        "cycleway", new float[]{4, 3}, "bridleway", new float[]{5, 3}, "steps", new float[]{1.5f, 1.5f});
    private static final Map<String, Road> WATERWAYS = Map.of("river", r(5, 0.8, 20, "#aad3df", null, 45), "canal", r(10, 1.0, 9, "#aad3df", null, 44),
        "stream", r(13, 0.8, 3, "#aad3df", null, 43), "drain", r(14, 0.7, 2, "#aad3df", null, 42), "ditch", r(14, 0.7, 2, "#aad3df", null, 42));

    /** A coastline chain assembled from one or more natural=coastline ways, direction preserved (land on the left). */
    private record Coast(int[] pts, boolean closed, boolean land, int[] box, double absArea) {}

    private record Place(int minZ, int maxZ, int size, boolean bold, int rank) {}
    private static final Map<String, Place> PLACES = new HashMap<>();
    static {
        PLACES.put("country", new Place(2, 6, 14, true, 0));
        for (String s : new String[]{"state", "province", "region"}) PLACES.put(s, new Place(4, 9, 13, true, 1));
        PLACES.put("city", new Place(4, 15, 14, true, 2));
        PLACES.put("town", new Place(7, 16, 12, true, 3));
        PLACES.put("island", new Place(7, 15, 11, false, 4));
        PLACES.put("village", new Place(10, 17, 11, false, 5));
        PLACES.put("hamlet", new Place(12, 18, 10, false, 6));
        PLACES.put("suburb", new Place(12, 17, 11, false, 6));
        PLACES.put("quarter", new Place(13, 18, 10, false, 6));
        PLACES.put("neighbourhood", new Place(14, 19, 10, false, 7));
        PLACES.put("islet", new Place(11, 17, 10, false, 7));
        PLACES.put("locality", new Place(14, 19, 10, false, 8));
    }
    private static final Map<String, Color> POI = Map.of("amenity", c("#734a08"), "shop", c("#ac39ac"), "tourism", c("#0092da"), "leisure", c("#0d8a3b"),
        "historic", c("#8a6d3b"), "railway", c("#d8402b"), "aeroway", c("#6a6a9a"), "office", c("#4f4fa0"));

    private static Area areaStyle(Map<String, String> tags) {
        if ("no".equals(tags.get("area"))) return null;
        for (Area s : AREAS) {
            String v = tags.get(s.key());
            if (v == null || v.equals("no")) continue;
            if (s.vals() == null || s.vals().contains(v)) return s;
        }
        return null;
    }

    private static boolean isAreaWay(Map<String, String> t, boolean closed) {
        if (!closed) return false;
        if ("yes".equals(t.get("area"))) return areaStyle(t) != null;
        if (t.containsKey("highway") || t.containsKey("barrier") || "coastline".equals(t.get("natural"))) return false;
        String ww = t.get("waterway");
        if (ww != null && WATERWAYS.containsKey(ww)) return false;
        return areaStyle(t) != null;
    }

    // ------------------------------------------------------------------ snapshot of rarely-changing structure
    private static final class Snap {
        long version;
        List<GeoDb.WayInfo> ways;
        List<GeoDb.RelInfo> rels = new ArrayList<>();
        Map<Long, int[]> relBox = new HashMap<>();
        Map<Long, int[]> wayBox = new HashMap<>();
        long coastVer = -1;
        List<Coast> coasts = List.of();
        byte[] blank;
    }

    private Snap snap() throws SQLException {
        long v = db.dataVersion.get();
        Snap s = snap;
        if (s != null && s.version == v) return s;
        synchronized (snapLock) {
            s = snap;
            if (s != null && s.version == v) return s;
            Snap n = new Snap();
            n.version = v;
            n.ways = db.wayIndex();
            for (GeoDb.WayInfo w : n.ways) n.wayBox.put(w.id(), new int[]{w.minLat(), w.minLon(), w.maxLat(), w.maxLon()});
            for (GeoDb.RelInfo r : db.styleRelations()) {
                int[] b = null;
                for (Elem.Member m : r.members()) {
                    int[] wb = n.wayBox.get(m.ref());
                    if (wb == null) continue;
                    if (b == null) b = wb.clone();
                    else { b[0] = Math.min(b[0], wb[0]); b[1] = Math.min(b[1], wb[1]); b[2] = Math.max(b[2], wb[2]); b[3] = Math.max(b[3], wb[3]); }
                }
                if (b != null) { n.rels.add(r); n.relBox.put(r.id(), b); }
            }
            long cv = db.coastVersion.get();
            if (s != null && s.coastVer == cv) { n.coasts = s.coasts; n.coastVer = cv; }
            else { n.coasts = buildCoasts(n); n.coastVer = cv; }
            n.blank = png(blankImage());
            snap = n;
            return n;
        }
    }

    private static long key(int lat, int lon) { return ((long) lat << 32) ^ (lon & 0xFFFFFFFFL); }

    private List<Coast> buildCoasts(Snap n) throws SQLException {
        List<Long> ids = new ArrayList<>();
        for (GeoDb.WayInfo w : n.ways) if (GeoDb.isCoast(w.tags())) ids.add(w.id());
        if (ids.isEmpty()) return List.of();
        Collections.sort(ids);
        Map<Long, int[]> geo = db.wayGeometries(ids);
        List<int[]> ways = new ArrayList<>();
        for (long id : ids) { int[] g = geo.get(id); if (g != null && g.length >= 4) ways.add(g); }
        int cnt = ways.size();
        Map<Long, ArrayDeque<Integer>> starts = new HashMap<>();
        Set<Long> ends = new HashSet<>();
        for (int i = 0; i < cnt; i++) {
            int[] w = ways.get(i);
            starts.computeIfAbsent(key(w[0], w[1]), k -> new ArrayDeque<>()).add(i);
            ends.add(key(w[w.length - 2], w[w.length - 1]));
        }
        boolean[] used = new boolean[cnt];
        List<Coast> out = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < cnt; i++) {
                if (used[i]) continue;
                int[] w = ways.get(i);
                if (pass == 0 && ends.contains(key(w[0], w[1]))) continue;      // pass 0: only true chain starts; pass 1: the rest (closed rings)
                used[i] = true;
                int[] buf = new int[Math.max(16, w.length * 2)];
                int len = 0;
                System.arraycopy(w, 0, buf, 0, w.length); len = w.length;
                boolean closed = false;
                while (true) {
                    if (len >= 8 && buf[0] == buf[len - 2] && buf[1] == buf[len - 1]) { closed = true; break; }
                    ArrayDeque<Integer> q = starts.get(key(buf[len - 2], buf[len - 1]));
                    Integer nx = null;
                    while (q != null && !q.isEmpty()) { int j = q.peekFirst(); if (used[j]) q.pollFirst(); else { nx = j; break; } }
                    if (nx == null) break;
                    used[nx] = true;
                    int[] nw = ways.get(nx);
                    if (len + nw.length > buf.length) buf = Arrays.copyOf(buf, Math.max(buf.length * 2, len + nw.length));
                    System.arraycopy(nw, 2, buf, len, nw.length - 2);
                    len += nw.length - 2;
                }
                int[] pts = Arrays.copyOf(buf, len);
                int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
                double area = 0;
                for (int k = 0; k < len; k += 2) {
                    box[0] = Math.min(box[0], pts[k]); box[2] = Math.max(box[2], pts[k]); box[1] = Math.min(box[1], pts[k + 1]); box[3] = Math.max(box[3], pts[k + 1]);
                    if (k + 3 < len) area += (double) pts[k + 1] * pts[k + 2] - (double) pts[k + 3] * pts[k];    // lon as x, lat as y
                }
                out.add(new Coast(pts, closed, area > 0, box, Math.abs(area)));
            }
        }
        out.sort((a, b) -> Double.compare(b.absArea(), a.absArea()));       // big landmasses first, so lakes/islands inside them paint on top
        return out;
    }

    /** Projects a lat/lon ring to tile pixels, dropping points closer than 0.4 px to the previous one (huge speedup at world zoom). */
    private static double[] projectDecimated(int[] ll, int z, double ox, double oy) {
        double[] out = new double[ll.length];
        int n = 0;
        double lx = 1e18, ly = 1e18;
        int last = ll.length - 2;
        for (int i = 0; i < ll.length; i += 2) {
            double[] p = proj(ll[i] / 1e7, ll[i + 1] / 1e7, z);
            double x = p[0] - ox, y = p[1] - oy;
            if (i == 0 || i == last || Math.abs(x - lx) >= 0.4 || Math.abs(y - ly) >= 0.4) { out[n++] = x; out[n++] = y; lx = x; ly = y; }
        }
        return Arrays.copyOf(out, n);
    }

    private BufferedImage blankImage() {
        BufferedImage im = new BufferedImage(T, T, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = im.createGraphics();
        g.setColor(oceanWorld ? OCEAN : LAND);
        g.fillRect(0, 0, T, T);
        g.dispose();
        return im;
    }

    static byte[] png(BufferedImage im) {
        try { ByteArrayOutputStream o = new ByteArrayOutputStream(); ImageIO.write(im, "png", o); return o.toByteArray(); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    // ------------------------------------------------------------------ projection and clipping
    private static double[] proj(double lat, double lon, int z) {
        double n = 256.0 * (1L << z);
        lat = Math.max(-85.0511, Math.min(85.0511, lat));
        double x = (lon + 180.0) / 360.0 * n;
        double s = Math.sin(Math.toRadians(lat));
        double y = (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * n;
        return new double[]{x, y};
    }

    private static double[] unproj(double x, double y, int z) {
        double n = 256.0 * (1L << z);
        return new double[]{Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y / n)))), x / n * 360.0 - 180.0};
    }

    /** Sutherland-Hodgman against the rectangle r = {xmin,ymin,xmax,ymax}. pts are flat x,y. */
    private static double[] clipPolygon(double[] pts, double[] r) {
        double[] cur = pts;
        for (int edge = 0; edge < 4 && cur.length >= 6; edge++) {
            List<double[]> out = new ArrayList<>();
            int n = cur.length / 2;
            double px = cur[(n - 1) * 2], py = cur[(n - 1) * 2 + 1];
            for (int i = 0; i < n; i++) {
                double cx = cur[i * 2], cy = cur[i * 2 + 1];
                boolean cin = inside(cx, cy, r, edge), pin = inside(px, py, r, edge);
                if (cin) { if (!pin) out.add(intersect(px, py, cx, cy, r, edge)); out.add(new double[]{cx, cy}); }
                else if (pin) out.add(intersect(px, py, cx, cy, r, edge));
                px = cx; py = cy;
            }
            cur = new double[out.size() * 2];
            for (int i = 0; i < out.size(); i++) { cur[i * 2] = out.get(i)[0]; cur[i * 2 + 1] = out.get(i)[1]; }
        }
        return cur;
    }

    private static boolean inside(double x, double y, double[] r, int edge) {
        switch (edge) { case 0: return x >= r[0]; case 1: return x <= r[2]; case 2: return y >= r[1]; default: return y <= r[3]; }
    }

    private static double[] intersect(double ax, double ay, double bx, double by, double[] r, int edge) {
        switch (edge) {
            case 0: return new double[]{r[0], ay + (by - ay) * (r[0] - ax) / (bx - ax)};
            case 1: return new double[]{r[2], ay + (by - ay) * (r[2] - ax) / (bx - ax)};
            case 2: return new double[]{ax + (bx - ax) * (r[1] - ay) / (by - ay), r[1]};
            default: return new double[]{ax + (bx - ax) * (r[3] - ay) / (by - ay), r[3]};
        }
    }

    /** Liang-Barsky per segment; returns pieces as {offsetAlongOriginal, flat points...}. */
    private static List<double[]> clipLine(double[] pts, double[] r) {
        List<double[]> out = new ArrayList<>();
        List<Double> cur = null;
        double curOff = 0, cum = 0;
        for (int i = 0; i + 3 < pts.length; i += 2) {
            double x0 = pts[i], y0 = pts[i + 1], dx = pts[i + 2] - x0, dy = pts[i + 3] - y0, seg = Math.hypot(dx, dy);
            double t0 = 0, t1 = 1;
            boolean vis = true;
            double[] p = {-dx, dx, -dy, dy}, q = {x0 - r[0], r[2] - x0, y0 - r[1], r[3] - y0};
            for (int k = 0; k < 4 && vis; k++) {
                if (p[k] == 0) { if (q[k] < 0) vis = false; }
                else {
                    double t = q[k] / p[k];
                    if (p[k] < 0) { if (t > t1) vis = false; else t0 = Math.max(t0, t); }
                    else { if (t < t0) vis = false; else t1 = Math.min(t1, t); }
                }
            }
            if (!vis) { flush(out, cur, curOff); cur = null; }
            else {
                if (cur != null && t0 == 0) { cur.add(x0 + dx * t1); cur.add(y0 + dy * t1); }
                else { flush(out, cur, curOff); cur = new ArrayList<>(); curOff = cum + seg * t0; cur.add(x0 + dx * t0); cur.add(y0 + dy * t0); cur.add(x0 + dx * t1); cur.add(y0 + dy * t1); }
                if (t1 < 1) { flush(out, cur, curOff); cur = null; }
            }
            cum += seg;
        }
        flush(out, cur, curOff);
        return out;
    }

    private static void flush(List<double[]> out, List<Double> cur, double off) {
        if (cur == null || cur.size() < 4) return;
        double[] a = new double[cur.size() + 1];
        a[0] = off;
        for (int i = 0; i < cur.size(); i++) a[i + 1] = cur.get(i);
        out.add(a);
    }

    private static Path2D path(double[] f, int from, boolean close) {
        Path2D.Double p = new Path2D.Double();
        p.moveTo(f[from], f[from + 1]);
        for (int i = from + 2; i + 1 < f.length; i += 2) p.lineTo(f[i], f[i + 1]);
        if (close) p.closePath();
        return p;
    }

    private static List<int[]> assembleRings(List<int[]> ways) {
        List<List<long[]>> pool = new ArrayList<>();
        for (int[] w : ways) {
            if (w.length < 4) continue;
            List<long[]> l = new ArrayList<>();
            for (int i = 0; i < w.length; i += 2) l.add(new long[]{w[i], w[i + 1]});
            pool.add(l);
        }
        List<int[]> rings = new ArrayList<>();
        while (!pool.isEmpty()) {
            List<long[]> cur = pool.remove(pool.size() - 1);
            boolean changed = true;
            while (!same(cur.get(0), cur.get(cur.size() - 1)) && changed) {
                changed = false;
                for (int i = 0; i < pool.size(); i++) {
                    List<long[]> w = pool.get(i);
                    long[] cs = cur.get(0), ce = cur.get(cur.size() - 1), ws = w.get(0), we = w.get(w.size() - 1);
                    if (same(ws, ce)) cur.addAll(w.subList(1, w.size()));
                    else if (same(we, ce)) { List<long[]> rv = new ArrayList<>(w); Collections.reverse(rv); cur.addAll(rv.subList(1, rv.size())); }
                    else if (same(we, cs)) { List<long[]> n = new ArrayList<>(w.subList(0, w.size() - 1)); n.addAll(cur); cur = n; }
                    else if (same(ws, cs)) { List<long[]> rv = new ArrayList<>(w); Collections.reverse(rv); List<long[]> n = new ArrayList<>(rv.subList(0, rv.size() - 1)); n.addAll(cur); cur = n; }
                    else continue;
                    pool.remove(i);
                    changed = true;
                    break;
                }
            }
            if (cur.size() >= 4 && same(cur.get(0), cur.get(cur.size() - 1))) {
                int[] f = new int[cur.size() * 2];
                for (int i = 0; i < cur.size(); i++) { f[i * 2] = (int) cur.get(i)[0]; f[i * 2 + 1] = (int) cur.get(i)[1]; }
                rings.add(f);
            }
        }
        return rings;
    }

    private static boolean same(long[] a, long[] b) { return a[0] == b[0] && a[1] == b[1]; }

    // ------------------------------------------------------------------ render
    byte[] render(int z, int x, int y) throws SQLException {
        Snap s = snap();
        double ox = (double) x * T, oy = (double) y * T;
        double[] nw = unproj(ox - PAD, oy - PAD, z), se = unproj(ox + T + PAD, oy + T + PAD, z);
        int aLat = (int) (se[0] * 1e7), bLat = (int) (nw[0] * 1e7), aLon = (int) (nw[1] * 1e7), bLon = (int) (se[1] * 1e7);

        List<GeoDb.WayInfo> candWays = new ArrayList<>();
        for (GeoDb.WayInfo w : s.ways) if (!(w.maxLat() < aLat || w.minLat() > bLat || w.maxLon() < aLon || w.minLon() > bLon)) candWays.add(w);
        List<GeoDb.RelInfo> candRels = new ArrayList<>();
        for (GeoDb.RelInfo r : s.rels) { int[] b = s.relBox.get(r.id()); if (!(b[2] < aLat || b[0] > bLat || b[3] < aLon || b[1] > bLon)) candRels.add(r); }
        List<Elem> nodes = db.taggedNodesIn(aLat, bLat, aLon, bLon);
        boolean coastHere = false;
        for (Coast cst : s.coasts) { int[] cb = cst.box(); if (!(cb[2] < aLat || cb[0] > bLat || cb[3] < aLon || cb[1] > bLon)) { coastHere = true; break; } }
        if (candWays.isEmpty() && candRels.isEmpty() && nodes.isEmpty() && !coastHere) return s.blank;

        Set<Long> need = new HashSet<>();
        Map<Long, Integer> boundary = new HashMap<>();
        List<Object[]> relDraw = new ArrayList<>();
        for (GeoDb.WayInfo w : candWays) {
            if (GeoDb.isCoast(w.tags())) continue;
            if (tiny(new int[]{w.minLat(), w.minLon(), w.maxLat(), w.maxLon()}, z) && !w.tags().containsKey("highway")) continue;
            need.add(w.id());
            if ("administrative".equals(w.tags().get("boundary"))) boundary.merge(w.id(), adminLevel(w.tags()), Math::min);
        }
        for (GeoDb.RelInfo r : candRels) {
            Map<String, String> tg = r.tags();
            if ("multipolygon".equals(tg.get("type"))) {
                Area st = areaStyle(tg);
                if (st != null && z >= st.minZ() && !tiny(s.relBox.get(r.id()), z)) { relDraw.add(new Object[]{r, st}); for (Elem.Member m : r.members()) need.add(m.ref()); }
            } else if ("administrative".equals(tg.get("boundary"))) {
                int lvl = adminLevel(tg);
                for (Elem.Member m : r.members()) { int[] wb = s.wayBox.get(m.ref()); if (wb != null && !tiny(wb, z)) { boundary.merge(m.ref(), lvl, Math::min); need.add(m.ref()); } }
            }
        }
        Map<Long, int[]> geo = db.wayGeometries(need);
        Map<Long, double[]> pix = new HashMap<>();
        for (Map.Entry<Long, int[]> e : geo.entrySet()) {
            int[] g = e.getValue();
            double[] f = new double[g.length];
            for (int i = 0; i < g.length; i += 2) { double[] p = proj(g[i] / 1e7, g[i + 1] / 1e7, z); f[i] = p[0] - ox; f[i + 1] = p[1] - oy; }
            pix.put(e.getKey(), f);
        }

        BufferedImage img = blankImage();
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        double[] R = {-60, -60, T + 60, T + 60};

        List<Object[]> areas = new ArrayList<>();       // {order, kind, ...}
        List<Object[]> labels = new ArrayList<>();      // {rank, text, kind, double[] pts}
        List<double[]> landRings = new ArrayList<>(), seaRings = new ArrayList<>();
        List<Object[]> coast = new ArrayList<>();
        for (GeoDb.WayInfo w : candWays) {
            double[] f = pix.get(w.id());
            int[] gi = geo.get(w.id());
            if (f == null || f.length < 4) continue;
            Map<String, String> tg = w.tags();
            boolean closed = gi.length >= 8 && gi[0] == gi[gi.length - 2] && gi[1] == gi[gi.length - 1];
            if ("coastline".equals(tg.get("natural"))) {
                if (closed && oceanWorld) {
                    double ar = 0;
                    for (int i = 0; i + 3 < gi.length; i += 2) ar += (double) gi[i + 1] * gi[i + 2] - (double) gi[i + 3] * gi[i];   // lon as x, lat as y
                    coast.add(new Object[]{Math.abs(ar), ar > 0, f});
                }
                continue;
            }
            if (isAreaWay(tg, closed)) {
                Area st = areaStyle(tg);
                if (st != null && z >= st.minZ()) {
                    areas.add(new Object[]{st.order(), "poly", f, st});
                    if (tg.get("name") != null && !tg.containsKey("building")) labels.add(new Object[]{7, tg.get("name"), "area", f});
                }
            }
        }
        for (Coast cst : s.coasts) {
            int[] cb = cst.box();
            if (cb[2] < aLat || cb[0] > bLat || cb[3] < aLon || cb[1] > bLon) continue;
            double[] f = projectDecimated(cst.pts(), z, ox, oy);
            if (f.length < 4) continue;
            if (cst.closed() && oceanWorld && f.length >= 6) {
                double[] poly = clipPolygon(f, R);
                if (poly.length >= 6) { g.setColor(cst.land() ? LAND : OCEAN); g.fill(path(poly, 0, true)); }
            }
            g.setColor(c("#9fc5d3"));
            g.setStroke(new BasicStroke(1f));
            for (double[] pc : clipLine(f, R)) g.draw(path(pc, 1, false));
        }
        for (Object[] rd : relDraw) {
            GeoDb.RelInfo r = (GeoDb.RelInfo) rd[0];
            List<int[]> outs = new ArrayList<>(), ins = new ArrayList<>();
            for (Elem.Member m : r.members()) { int[] gi = geo.get(m.ref()); if (gi != null) (m.role().equals("inner") ? ins : outs).add(gi); }
            Path2D.Double mp = new Path2D.Double(Path2D.WIND_EVEN_ODD);
            for (List<int[]> set : List.of(assembleRings(outs), assembleRings(ins))) {
                for (int[] ring : set) {
                    double[] f = new double[ring.length];
                    for (int i = 0; i < ring.length; i += 2) { double[] p = proj(ring[i] / 1e7, ring[i + 1] / 1e7, z); f[i] = p[0] - ox; f[i + 1] = p[1] - oy; }
                    double[] cl = clipPolygon(f, R);
                    if (cl.length >= 6) mp.append(path(cl, 0, true), false);
                }
            }
            Area st = (Area) rd[1];
            areas.add(new Object[]{st.order(), "multi", mp, st});
            String nm = r.tags().get("name");
            if (nm != null) { List<int[]> rs = assembleRings(outs); if (!rs.isEmpty()) { int[] ring = rs.get(0); double[] f = new double[ring.length]; for (int i = 0; i < ring.length; i += 2) { double[] p = proj(ring[i] / 1e7, ring[i + 1] / 1e7, z); f[i] = p[0] - ox; f[i + 1] = p[1] - oy; } labels.add(new Object[]{7, nm, "area", f}); } }
        }
        areas.sort(Comparator.comparingInt(o -> (Integer) o[0]));
        for (Object[] ar : areas) {
            Area st = (Area) ar[3];
            if (ar[1].equals("poly")) {
                double[] cl = clipPolygon((double[]) ar[2], R);
                if (cl.length >= 6) { g.setColor(st.fill()); g.fill(path(cl, 0, true)); }
                if (st.outline() != null) for (double[] pc : clipLine((double[]) ar[2], R)) { g.setColor(st.outline()); g.setStroke(new BasicStroke(0.8f)); g.draw(path(pc, 1, false)); }
            } else { g.setColor(st.fill()); g.fill((Path2D) ar[2]); }
        }

        // ---- lines
        List<Object[]> lines = new ArrayList<>();   // {layer, order, casing, cw, fill, w, dash, pts, kind, name}
        for (GeoDb.WayInfo wi : candWays) {
            double[] f = pix.get(wi.id());
            int[] gi = geo.get(wi.id());
            if (f == null || f.length < 4) continue;
            Map<String, String> tg = wi.tags();
            boolean closed = gi.length >= 8 && gi[0] == gi[gi.length - 2] && gi[1] == gi[gi.length - 1];
            if (isAreaWay(tg, closed)) continue;
            int layer = 0;
            try { layer = Integer.parseInt(tg.getOrDefault("layer", "0")); } catch (NumberFormatException ignored) {}
            if (tg.containsKey("bridge") && !"no".equals(tg.get("bridge"))) layer = Math.max(layer, 1);
            if (tg.containsKey("tunnel") && !"no".equals(tg.get("tunnel"))) layer = Math.min(layer, -1);
            String hw = tg.get("highway");
            if (hw != null && HIGHWAYS.containsKey(hw) && z >= HIGHWAYS.get(hw).minZ()) {
                Road rs = HIGHWAYS.get(hw);
                double w = width(rs, z);
                lines.add(new Object[]{layer, rs.order(), rs.casing(), rs.casing() == null ? 0.0 : w + 2 * Math.max(0.7, w * 0.14), rs.fill(), w, DASH.get(hw), f, "road", tg.get("name")});
                continue;
            }
            String ww = tg.get("waterway");
            if (ww != null && WATERWAYS.containsKey(ww) && z >= WATERWAYS.get(ww).minZ()) { Road rs = WATERWAYS.get(ww); lines.add(new Object[]{layer, rs.order(), null, 0.0, rs.fill(), width(rs, z), null, f, "water", null}); continue; }
            if ("coastline".equals(tg.get("natural"))) { lines.add(new Object[]{0, 5, null, 0.0, c("#9fc5d3"), 1.0, null, f, "coast", null}); continue; }
            String rw = tg.get("railway");
            if (rw != null && Set.of("rail", "light_rail", "narrow_gauge", "subway", "tram", "monorail").contains(rw) && z >= (rw.equals("rail") ? 8 : 13)) {
                lines.add(new Object[]{layer, 41, null, 0.0, c(rw.equals("rail") ? "#999999" : "#bbbbbb"), z < 13 ? 1.0 : 2.0, null, f, "rail", null});
                continue;
            }
            String aw = tg.get("aeroway");
            if (("runway".equals(aw) && z >= 11) || ("taxiway".equals(aw) && z >= 13)) { lines.add(new Object[]{0, 45, null, 0.0, c("#bbbbcc"), "runway".equals(aw) ? width(new Road(11, 2.0, 18, null, null, 0), z) : 2.0, null, f, "road", null}); continue; }
            if ("ferry".equals(tg.get("route")) && z >= 9) lines.add(new Object[]{0, 6, null, 0.0, c("#6666ff"), 1.2, new float[]{6, 4}, f, "road", null});
        }
        for (int layer : lines.stream().map(l -> (Integer) l[0]).collect(java.util.stream.Collectors.toCollection(TreeSet::new))) {
            List<Object[]> grp = new ArrayList<>();
            for (Object[] l : lines) if ((Integer) l[0] == layer) grp.add(l);
            grp.sort(Comparator.comparingInt(l -> (Integer) l[1]));
            for (Object[] l : grp) if (l[2] != null && l[6] == null) stroke(g, (double[]) l[7], (Color) l[2], (Double) l[3], null, R);
            for (Object[] l : grp) {
                stroke(g, (double[]) l[7], (Color) l[4], (Double) l[5], (float[]) l[6], R);
                if ("rail".equals(l[8]) && z >= 13) stroke(g, (double[]) l[7], Color.WHITE, 1.0, new float[]{8, 8}, R);
                if ("road".equals(l[8]) && l[9] != null && z >= 14 && (Double) l[5] >= 3) labels.add(new Object[]{8, l[9], "road", l[7]});
            }
        }
        // ---- admin boundaries
        List<Map.Entry<Long, Integer>> bl = new ArrayList<>(boundary.entrySet());
        bl.sort((p, q) -> q.getValue() - p.getValue());
        for (Map.Entry<Long, Integer> e : bl) {
            double[] f = pix.get(e.getKey());
            if (f == null) continue;
            int lvl = e.getValue();
            Object[] sp = lvl == 2 ? new Object[]{2, 2.2, "#8d618b", new float[]{10, 4, 2, 4}} : lvl == 3 ? new Object[]{3, 1.6, "#9e7ba0", new float[]{8, 4}}
                : lvl == 4 ? new Object[]{4, 1.5, "#9e7ba0", new float[]{7, 3, 2, 3}} : lvl == 5 ? new Object[]{7, 1.2, "#b095b2", new float[]{6, 3}}
                : lvl == 6 ? new Object[]{8, 1.1, "#b095b2", new float[]{6, 3}} : lvl == 7 ? new Object[]{10, 1.0, "#c0aac2", new float[]{5, 3}}
                : lvl == 8 ? new Object[]{11, 1.0, "#c0aac2", new float[]{4, 3}} : null;
            if (sp != null && z >= (Integer) sp[0]) stroke(g, f, c((String) sp[2]), (Double) sp[1], (float[]) sp[3], R);
        }

        // ---- text
        FontRenderContext frc = g.getFontRenderContext();
        List<Rectangle2D> placed = new ArrayList<>();
        class Node { int rank; long id, pop; double x, y; String name, kind; Object a; boolean b; }
        List<Node> nl = new ArrayList<>();
        for (Elem n : nodes) {
            double[] p = proj(n.lat / 1e7, n.lon / 1e7, z);
            Node nd = new Node();
            nd.id = n.id; nd.x = p[0] - ox; nd.y = p[1] - oy; nd.name = n.tags.get("name");
            try { nd.pop = Long.parseLong(n.tags.getOrDefault("population", "0")); } catch (NumberFormatException ignored) {}
            String pl = n.tags.get("place");
            if (pl != null && PLACES.containsKey(pl) && nd.name != null) {
                Place pp = PLACES.get(pl);
                if (pl.equals("country") && "yes".equals(n.tags.get("dependency")) && z < 5) continue;     // territories only once there is room
                if (z >= pp.minZ() && z <= pp.maxZ()) { nd.rank = pp.rank(); nd.kind = pl; nd.a = pp.size(); nd.b = pp.bold(); nl.add(nd); }
                continue;
            }
            if (z >= 16) for (Map.Entry<String, Color> pe : POI.entrySet()) if (n.tags.containsKey(pe.getKey()) && !"no".equals(n.tags.get(pe.getKey()))) { nd.rank = 9; nd.kind = "poi"; nd.a = pe.getValue(); nl.add(nd); break; }
        }
        nl.sort(Comparator.<Node>comparingInt(n -> n.rank).thenComparingLong(n -> -n.pop).thenComparingLong(n -> n.id));
        for (Node n : nl) {
            if (n.kind.equals("poi")) {
                g.setColor((Color) n.a); g.fill(new Ellipse2D.Double(n.x - 3, n.y - 3, 6, 6)); g.setColor(Color.WHITE); g.setStroke(new BasicStroke(1f)); g.draw(new Ellipse2D.Double(n.x - 3, n.y - 3, 6, 6));
                if (n.name != null && z >= 17) placeText(g, frc, placed, n.x, n.y + 12, n.name, font(10, false), (Color) n.a, 0);
                continue;
            }
            int size = (Integer) n.a;
            boolean dot = (n.kind.equals("city") || n.kind.equals("town") || n.kind.equals("village")) && z <= 12;
            if (dot) { double rr = n.kind.equals("city") ? 4 : n.kind.equals("town") ? 3 : 2; g.setColor(c("#282828")); g.fill(new Ellipse2D.Double(n.x - rr, n.y - rr, 2 * rr, 2 * rr)); g.setColor(Color.WHITE); g.setStroke(new BasicStroke(1f)); g.draw(new Ellipse2D.Double(n.x - rr, n.y - rr, 2 * rr, 2 * rr)); }
            String text = n.kind.equals("country") ? n.name.toUpperCase() : n.name;
            placeText(g, frc, placed, n.x, n.y - (dot ? size * 0.9 : 0), text, font(size + (z > 10 && (n.kind.equals("city") || n.kind.equals("town")) ? 1 : 0), n.b), n.kind.equals("island") ? c("#4d80b3") : c("#222222"), 0);
        }
        labels.sort(Comparator.comparingInt(l -> (Integer) l[0]));
        for (Object[] l : labels) {
            String text = (String) l[1];
            double[] f = (double[]) l[3];
            if (l[2].equals("area")) {
                if (z < 12 || f.length < 6) continue;
                double[] ctr = centroid(f);
                double minx = Double.MAX_VALUE, maxx = -Double.MAX_VALUE;
                for (int i = 0; i < f.length; i += 2) { minx = Math.min(minx, f[i]); maxx = Math.max(maxx, f[i]); }
                Font fo = font(10, false);
                double tw = new TextLayout(text, fo, frc).getBounds().getWidth();
                if (tw > (maxx - minx) * 1.1 || ctr[0] < 0 || ctr[0] >= T || ctr[1] < 0 || ctr[1] >= T) continue;
                placeText(g, frc, placed, ctr[0], ctr[1], text, fo, c("#4d6f8f"), 1);
            } else {
                Font fo = font(10, false);
                double tw = new TextLayout(text, fo, frc).getBounds().getWidth();
                double bx = 0, by = 0, ba = 0, blen = 0;
                for (int i = 0; i + 3 < f.length; i += 2) {
                    double mx = (f[i] + f[i + 2]) / 2, my = (f[i + 1] + f[i + 3]) / 2, ln = Math.hypot(f[i + 2] - f[i], f[i + 3] - f[i + 1]);
                    if (ln > blen && ln > tw + 6 && mx > 8 && mx < T - 8 && my > 8 && my < T - 8) { blen = ln; bx = mx; by = my; ba = Math.atan2(f[i + 3] - f[i + 1], f[i + 2] - f[i]); }
                }
                if (blen == 0) continue;
                if (ba > Math.PI / 2) ba -= Math.PI; else if (ba < -Math.PI / 2) ba += Math.PI;
                placeText(g, frc, placed, bx, by, text, fo, c("#464646"), 1, ba);
            }
        }
        g.dispose();
        return png(img);
    }

    private static boolean tiny(int[] b, int z) {
        double[] p0 = proj(b[0] / 1e7, b[1] / 1e7, z), p1 = proj(b[2] / 1e7, b[3] / 1e7, z);
        return Math.max(Math.abs(p1[0] - p0[0]), Math.abs(p1[1] - p0[1])) < 0.8;
    }

    private static int adminLevel(Map<String, String> t) {
        try { return Integer.parseInt(t.getOrDefault("admin_level", "9").split(";")[0].trim()); } catch (NumberFormatException e) { return 9; }
    }

    private static double width(Road r, int z) { return Math.min(r.max(), r.base() * Math.pow(1.3, z - r.minZ())); }

    private static void stroke(Graphics2D g, double[] pts, Color col, double w, float[] dash, double[] R) {
        for (double[] pc : clipLine(pts, R)) {
            float[] pts2 = null;
            BasicStroke bs = dash == null ? new BasicStroke((float) w, w >= 3 ? BasicStroke.CAP_ROUND : BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND)
                : new BasicStroke((float) w, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10f, dash, (float) (pc[0] % period(dash)));
            g.setColor(col);
            g.setStroke(bs);
            g.draw(path(pc, 1, false));
        }
    }

    private static double period(float[] d) { double s = 0; for (float v : d) s += v; return s; }

    private static double[] centroid(double[] f) {
        double a = 0, cx = 0, cy = 0;
        int n = f.length / 2;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            double cr = f[i * 2] * f[j * 2 + 1] - f[j * 2] * f[i * 2 + 1];
            a += cr; cx += (f[i * 2] + f[j * 2]) * cr; cy += (f[i * 2 + 1] + f[j * 2 + 1]) * cr;
        }
        if (Math.abs(a) < 1e-9) { double sx = 0, sy = 0; for (int i = 0; i < n; i++) { sx += f[i * 2]; sy += f[i * 2 + 1]; } return new double[]{sx / n, sy / n}; }
        return new double[]{cx / (3 * a), cy / (3 * a)};
    }

    private static final Map<Integer, Font> FONTS = new HashMap<>();

    private static Font font(int size, boolean bold) {
        return FONTS.computeIfAbsent(size * 2 + (bold ? 1 : 0), k -> new Font(Font.DIALOG, bold ? Font.BOLD : Font.PLAIN, size));
    }

    private static boolean placeText(Graphics2D g, FontRenderContext frc, List<Rectangle2D> placed, double cx, double cy, String text, Font f, Color fill, int halo) {
        return placeText(g, frc, placed, cx, cy, text, f, fill, halo == 0 ? 2 : halo, 0);
    }

    private static boolean placeText(Graphics2D g, FontRenderContext frc, List<Rectangle2D> placed, double cx, double cy, String text, Font f, Color fill, int halo, double angle) {
        TextLayout tl = new TextLayout(text, f, frc);
        Rectangle2D b = tl.getBounds();
        Shape sh = tl.getOutline(AffineTransform.getTranslateInstance(cx - b.getWidth() / 2 - b.getX(), cy - b.getY() - b.getHeight() / 2));
        if (angle != 0) sh = AffineTransform.getRotateInstance(angle, cx, cy).createTransformedShape(sh);
        Rectangle2D box = sh.getBounds2D();
        box.setRect(box.getX() - 2, box.getY() - 2, box.getWidth() + 4, box.getHeight() + 4);
        for (Rectangle2D p : placed) if (p.intersects(box)) return false;
        placed.add(box);
        g.setStroke(new BasicStroke(halo * 2f + 1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(new Color(255, 255, 255, 235));
        g.draw(sh);
        g.setColor(fill);
        g.fill(sh);
        return true;
    }
}
