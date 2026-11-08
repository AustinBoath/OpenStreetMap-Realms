package realms;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Minimal ESRI shapefile (.shp + .dbf) reader: points, polylines and polygons (plain, M and Z variants). Geometry only, in lon/lat. */
final class Shapefile {
    /** One feature: parts are point lists as flat [lon,lat,lon,lat...]; attrs come from the .dbf. */
    record Feature(int type, List<double[]> parts, Map<String, String> attrs) {}

    private Shapefile() {}

    static List<Feature> read(Path shp) throws IOException {
        String base = shp.toString().substring(0, shp.toString().length() - 4);
        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(shp));
        b.order(ByteOrder.BIG_ENDIAN);
        if (b.getInt(0) != 9994) throw new IOException("Not a shapefile: " + shp);
        List<Map<String, String>> dbf = readDbf(Paths.get(base + ".dbf"));
        List<Feature> out = new ArrayList<>();
        int pos = 100, idx = 0;
        while (pos + 8 <= b.limit()) {
            b.order(ByteOrder.BIG_ENDIAN);
            int lenWords = b.getInt(pos + 4);
            int start = pos + 8;
            pos = start + lenWords * 2;
            b.order(ByteOrder.LITTLE_ENDIAN);
            int type = b.getInt(start);
            Map<String, String> attrs = idx < dbf.size() ? dbf.get(idx) : Map.of();
            idx++;
            if (type == 0) continue;
            List<double[]> parts = new ArrayList<>();
            if (type == 1 || type == 11 || type == 21) {
                parts.add(new double[]{b.getDouble(start + 4), b.getDouble(start + 12)});
            } else if (type == 3 || type == 5 || type == 13 || type == 15 || type == 23 || type == 25) {
                int numParts = b.getInt(start + 36), numPoints = b.getInt(start + 40);
                int partsAt = start + 44, ptsAt = partsAt + 4 * numParts;
                for (int p = 0; p < numParts; p++) {
                    int from = b.getInt(partsAt + 4 * p), to = p + 1 < numParts ? b.getInt(partsAt + 4 * (p + 1)) : numPoints;
                    double[] f = new double[(to - from) * 2];
                    for (int i = from; i < to; i++) { f[(i - from) * 2] = b.getDouble(ptsAt + 16 * i); f[(i - from) * 2 + 1] = b.getDouble(ptsAt + 16 * i + 8); }
                    parts.add(f);
                }
            } else continue;   // multipoint, patches...: not needed
            out.add(new Feature(type, parts, attrs));
        }
        return out;
    }

    static List<Map<String, String>> readDbf(Path dbf) throws IOException {
        List<Map<String, String>> rows = new ArrayList<>();
        if (!Files.exists(dbf)) return rows;
        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(dbf)).order(ByteOrder.LITTLE_ENDIAN);
        int n = b.getInt(4), headerLen = b.getShort(8) & 0xFFFF, recLen = b.getShort(10) & 0xFFFF;
        List<String> names = new ArrayList<>();
        List<Integer> lens = new ArrayList<>();
        for (int p = 32; p < headerLen - 1 && b.get(p) != 0x0D; p += 32) {
            int e = p;
            while (e < p + 11 && b.get(e) != 0) e++;
            names.add(new String(b.array(), p, e - p, StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT));
            lens.add(b.get(p + 16) & 0xFF);
        }
        for (int r = 0; r < n; r++) {
            int at = headerLen + r * recLen;
            if (at + recLen > b.limit()) break;
            Map<String, String> m = new HashMap<>();
            int o = at + 1;
            for (int i = 0; i < names.size(); i++) {
                m.put(names.get(i), new String(b.array(), o, lens.get(i), StandardCharsets.UTF_8).trim());
                o += lens.get(i);
            }
            rows.add(m);
        }
        return rows;
    }

    /** Signed area in lon/lat; positive = counter-clockwise. */
    static double area(double[] f) {
        double a = 0;
        for (int i = 0; i + 3 < f.length; i += 2) a += f[i] * f[i + 3] - f[i + 2] * f[i + 1];
        return a / 2;
    }
}
