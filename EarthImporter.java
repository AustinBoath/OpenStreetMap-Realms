package realms;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.*;

/**
 * The "Earth" planet preset: loads Natural Earth 1:50m (public domain) into a planet as ordinary OSM-style data:
 * land as natural=coastline (land on the left, like OSM), lakes, rivers, country borders, country names and cities.
 * It is real, editable map data - not a background image.
 */
final class EarthImporter {
    interface Progress { void step(int percent, String message); }

    private EarthImporter() {}

    static boolean available(Path dir) { return java.nio.file.Files.isRegularFile(dir.resolve("ne_50m_land.shp")); }

    private static int e7(double v) { return (int) Math.round(v * 1e7); }

    private static Map<String, String> tags(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) if (kv[i + 1] != null && !kv[i + 1].isBlank()) m.put(kv[i], kv[i + 1]);
        return m;
    }

    private static double[] dedupe(double[] f) {
        double[] o = new double[f.length];
        int n = 0;
        for (int i = 0; i < f.length; i += 2) {
            if (n >= 2 && o[n - 2] == f[i] && o[n - 1] == f[i + 1]) continue;
            o[n++] = Math.max(-180, Math.min(180, f[i])); o[n++] = Math.max(-90, Math.min(90, f[i + 1]));
        }
        return Arrays.copyOf(o, n);
    }

    private static double[] reversed(double[] f) {
        double[] r = new double[f.length];
        for (int i = 0, j = f.length - 2; i < f.length; i += 2, j -= 2) { r[i] = f[j]; r[i + 1] = f[j + 1]; }
        return r;
    }

    /** Adds an open or closed polyline as one or more ways of at most 1999 nodes (neighbouring ways share their end node). */
    private static void addLine(GeoDb.Bulk b, double[] f, boolean closed, Map<String, String> tags) throws SQLException {
        int total = f.length / 2;
        if (total < 2) return;
        long[] ids = new long[total];
        int[] ll = new int[total * 2];
        int unique = closed ? total - 1 : total;
        for (int i = 0; i < unique; i++) { ll[i * 2] = e7(f[i * 2 + 1]); ll[i * 2 + 1] = e7(f[i * 2]); ids[i] = b.node(ll[i * 2], ll[i * 2 + 1], Map.of()); }
        if (closed) { ids[total - 1] = ids[0]; ll[(total - 1) * 2] = ll[0]; ll[(total - 1) * 2 + 1] = ll[1]; }
        int start = 0;
        while (true) {
            int end = Math.min(start + 1998, total - 1);
            b.way(Arrays.copyOfRange(ids, start, end + 1), Arrays.copyOfRange(ll, start * 2, (end + 1) * 2), tags);
            if (end == total - 1) break;
            start = end;
        }
    }

    static void load(GeoDb db, long adminUid, Path dir, Progress progress) throws Exception {
        if (!available(dir)) throw new IllegalStateException("Earth data not found in " + dir + " (expected the Natural Earth shapefiles; see data/earth/README.txt)");
        Progress p = progress != null ? progress : (a, m) -> {};
        db.bulkLoad(adminUid, "Natural Earth 1:50m import (public domain)", b -> {
            p.step(2, "Reading land shapes...");
            int rings = 0;
            for (Shapefile.Feature f : Shapefile.read(dir.resolve("ne_50m_land.shp"))) {
                for (double[] part : f.parts()) {
                    double[] r = dedupe(part);
                    if (r.length < 8) continue;
                    if (r[0] != r[r.length - 2] || r[1] != r[r.length - 1]) { r = Arrays.copyOf(r, r.length + 2); r[r.length - 2] = r[0]; r[r.length - 1] = r[1]; }
                    // ESRI: outer rings clockwise, holes counter-clockwise. OSM coastline: land on the left. Reversing every ring satisfies both.
                    addLine(b, reversed(r), true, tags("natural", "coastline", "source", "Natural Earth"));
                    rings++;
                }
            }
            p.step(30, "Land done (" + rings + " coastline rings). Lakes...");
            for (Shapefile.Feature f : Shapefile.read(dir.resolve("ne_50m_lakes.shp"))) {
                for (double[] part : f.parts()) {
                    double[] r = dedupe(part);
                    if (Shapefile.area(r) >= 0 || r.length / 2 < 4 || r.length / 2 > 1999) continue;     // holes (islands in lakes) and oversize rings are skipped
                    addLine(b, r, true, tags("natural", "water", "water", "lake", "name", f.attrs().get("name")));
                }
            }
            p.step(45, "Rivers...");
            for (Shapefile.Feature f : Shapefile.read(dir.resolve("ne_50m_rivers_lake_centerlines.shp"))) {
                for (double[] part : f.parts()) addLine(b, dedupe(part), false, tags("waterway", "river", "name", f.attrs().get("name")));
            }
            p.step(60, "Country borders...");
            for (Shapefile.Feature f : Shapefile.read(dir.resolve("ne_50m_admin_0_boundary_lines_land.shp"))) {
                boolean disputed = String.valueOf(f.attrs().get("featurecla")).toLowerCase(Locale.ROOT).contains("disputed");
                for (double[] part : f.parts()) addLine(b, dedupe(part), false, tags("boundary", "administrative", "admin_level", "2", "disputed", disputed ? "yes" : null));
            }
            p.step(75, "Country names...");
            for (Shapefile.Feature f : Shapefile.read(dir.resolve("ne_50m_admin_0_countries.shp"))) {
                try {
                    double lon = Double.parseDouble(f.attrs().get("label_x")), lat = Double.parseDouble(f.attrs().get("label_y"));
                    String type = String.valueOf(f.attrs().get("type"));
                    boolean dependency = type.equals("Dependency") || type.equals("Lease") || type.equals("Indeterminate");
                    String pop = null;
                    try { pop = String.valueOf((long) Double.parseDouble(f.attrs().get("pop_est"))); } catch (RuntimeException ignored) {}
                    b.node(e7(lat), e7(lon), tags("place", "country", "name", f.attrs().get("name"), "population", pop, "dependency", dependency ? "yes" : null, "source", "Natural Earth"));
                } catch (RuntimeException ignored) {}
            }
            p.step(85, "Cities...");
            for (Shapefile.Feature f : Shapefile.read(dir.resolve("ne_50m_populated_places_simple.shp"))) {
                double[] pt = f.parts().get(0);
                long pop = 0;
                try { pop = (long) Double.parseDouble(f.attrs().getOrDefault("pop_max", "0")); } catch (NumberFormatException ignored) {}
                boolean capital = "1".equals(f.attrs().get("adm0cap")) || String.valueOf(f.attrs().get("featurecla")).equals("Admin-0 capital");
                String kind = pop >= 1_000_000 || capital ? "city" : pop >= 100_000 ? "town" : "village";
                b.node(e7(pt[1]), e7(pt[0]), tags("place", kind, "name", f.attrs().get("name"), "capital", capital ? "yes" : null, "population", pop > 0 ? String.valueOf(pop) : null, "source", "Natural Earth"));
            }
            p.step(95, "Saving...");
        });
        p.step(100, "Earth ready.");
    }
}
