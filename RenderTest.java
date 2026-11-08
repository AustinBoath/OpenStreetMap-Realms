package realms;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public class RenderTest {
    static StringBuilder x = new StringBuilder();
    static int nid = 0, wid = 0;
    static long cs;
    static int node(double lat, double lon, String... tags) {
        nid--; x.append("<node id='").append(nid).append("' lat='").append(lat).append("' lon='").append(lon).append("' changeset='").append(cs).append("' version='0'>");
        for (int i = 0; i < tags.length; i += 2) x.append("<tag k='").append(tags[i]).append("' v='").append(tags[i + 1]).append("'/>");
        x.append("</node>\n"); return nid;
    }
    static int way(int[] nds, String... tags) {
        wid--; x.append("<way id='").append(wid).append("' changeset='").append(cs).append("' version='0'>");
        for (int n : nds) x.append("<nd ref='").append(n).append("'/>");
        for (int i = 0; i < tags.length; i += 2) x.append("<tag k='").append(tags[i]).append("' v='").append(tags[i + 1]).append("'/>");
        x.append("</way>\n"); return wid;
    }
    static int[] ring(double clat, double clon, double r, int n, double wob) {
        int[] a = new int[n + 1];
        for (int i = 0; i < n; i++) { double t = 2 * Math.PI * i / n, rr = r * (1 + wob * Math.sin(5 * t) + wob * .5 * Math.cos(3 * t)); a[i] = node(clat + rr * Math.sin(t) * .8, clon + rr * Math.cos(t)); }
        a[n] = a[0]; return a;
    }
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("realms render ");
        PlanetManager pm = new PlanetManager(root);
        PlanetMeta p = pm.create("Render World", args.length > 0 ? args[0] : "ENDLESS_OCEAN", "boss", "secret1");
        try (GeoDb db = new GeoDb(pm.dir(p.id).resolve("db"))) {
            cs = db.createChangeset(1, Map.of());
            way(ring(10, 10, 1.0, 60, 0.18), "natural", "coastline");
            way(ring(10.2, 10.1, 0.12, 20, 0), "natural", "water", "name", "Lake Ogieff");
            int[] fo = ring(9.5, 9.5, 0.3, 16, 0), fi = ring(9.5, 9.5, 0.1, 10, 0);
            int fw = way(fo), iw = way(fi);
            int[] pa = {node(10, 9), node(10, 10), node(10, 11)};
            way(pa, "highway", "primary", "name", "Coast Highway");
            way(new int[]{node(9, 10), pa[1], node(10.9, 10)}, "highway", "secondary", "name", "Meridian Road");
            node(10, 10, "place", "city", "name", "Port Arhet");
            for (int i = -4; i <= 4; i++) {
                way(new int[]{node(10 + i * .0015, 9.99), node(10 + i * .0015, 10.01)}, "highway", "residential", "name", "Street " + i);
                way(new int[]{node(9.99, 10 + i * .0015), node(10.01, 10 + i * .0015)}, "highway", "residential");
            }
            for (int i = -3; i < 3; i++) for (int j = -3; j < 3; j++) {
                double la = 10.0005 + i * .0015 + .0004, lo = 10.0005 + j * .0015 + .0004;
                int[] b = {node(la, lo), node(la + .0005, lo), node(la + .0005, lo + .0006), node(la, lo + .0006)};
                way(new int[]{b[0], b[1], b[2], b[3], b[0]}, "building", "yes");
            }
            node(10.0007, 10.0011, "amenity", "cafe", "name", "Cafe");
            node(10.3, 9.0, "place", "town", "name", "Westhaven");
            node(11.5, 10, "place", "country", "name", "Republic of Test");
            int[] bw = new int[11]; for (int i = 0; i < 11; i++) bw[i] = node(10.9, 9 + i * .2);
            int bwy = way(bw);
            int[] rv = new int[10]; for (int i = 0; i < 10; i++) rv[i] = node(10.2 + i * .05, 9.2 + i * .07);
            way(rv, "waterway", "river");
            int[] rl = new int[20]; for (int i = 0; i < 20; i++) rl[i] = node(9.8 + i * .02, 9 + i * .1);
            way(rl, "railway", "rail");
            String create = "<osmChange><create>" + x + "</create></osmChange>";
            // relations are created after ways resolved: do them in a second upload using real ids
            List<GeoDb.DiffEntry> d = db.upload(cs, 1, create);
            long forestWay = d.stream().filter(e -> e.type() == 'w' && e.oldId() == fw).findFirst().get().newId();
            long holeWay = d.stream().filter(e -> e.type() == 'w' && e.oldId() == iw).findFirst().get().newId();
            long bWay = d.stream().filter(e -> e.type() == 'w' && e.oldId() == bwy).findFirst().get().newId();
            db.upload(cs, 1, "<osmChange><create>"
                + "<relation id='-1' changeset='" + cs + "'><member type='way' ref='" + forestWay + "' role='outer'/><member type='way' ref='" + holeWay + "' role='inner'/><tag k='type' v='multipolygon'/><tag k='landuse' v='forest'/><tag k='name' v='Greenwood'/></relation>"
                + "<relation id='-2' changeset='" + cs + "'><member type='way' ref='" + bWay + "' role='outer'/><tag k='type' v='boundary'/><tag k='boundary' v='administrative'/><tag k='admin_level' v='4'/></relation>"
                + "</create></osmChange>");
            System.out.println("data: " + db.stats());
            TileRenderer tr = new TileRenderer(db, p);
            int[][] views = {{3, 0, 0, 2}, {7, 10, 10, 3}, {11, 10, 10, 3}, {14, 10, 10, 3}, {17, 10, 10, 3}};
            for (int[] v : views) {
                int z = v[0]; double n = 256.0 * (1L << z);
                int tx = (int) (((v[2] + 180) / 360.0 * n) / 256), ty = (int) (((1 - Math.log(Math.tan(Math.toRadians(v[1])) + 1 / Math.cos(Math.toRadians(v[1]))) / Math.PI) / 2 * n) / 256);
                int k = v[3];
                BufferedImage m = new BufferedImage(256 * k, 256 * k, BufferedImage.TYPE_INT_RGB);
                long t0 = System.nanoTime();
                for (int i = 0; i < k; i++) for (int j = 0; j < k; j++)
                    m.getGraphics().drawImage(ImageIO.read(new ByteArrayInputStream(tr.render(z, tx - k / 2 + i, ty - k / 2 + j))), i * 256, j * 256, null);
                System.out.printf("z%d: %d tiles in %.0f ms%n", z, k * k, (System.nanoTime() - t0) / 1e6);
                ImageIO.write(m, "png", new File("/tmp/rt_z" + z + ".png"));
            }
        }
        PlanetManager.deleteTree(root);
    }
}
