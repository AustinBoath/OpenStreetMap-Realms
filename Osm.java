package realms;

import java.time.Instant;
import java.util.*;

/** OSM 0.6 XML / JSON serialisation. */
final class Osm {
    private Osm() {}

    static String ts(long epoch) { return Instant.ofEpochSecond(epoch).toString(); }

    static String deg(int v) {
        long a = Math.abs((long) v);
        return (v < 0 ? "-" : "") + (a / 10_000_000L) + "." + String.format("%07d", a % 10_000_000L);
    }

    static String esc(String s) {
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&apos;"); break;
                case '\n': b.append("&#10;"); break;
                case '\r': b.append("&#13;"); break;
                case '\t': b.append("&#9;"); break;
                default: if (c >= 0x20 || c == 0) b.append(c);
            }
        }
        return b.toString();
    }

    static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n";
    static final String OSM_OPEN = "<osm version=\"0.6\" generator=\"" + Version.GENERATOR + "\" copyright=\"Planet contributors\" attribution=\"\" license=\"\">\n";

    static void xmlElem(StringBuilder b, Elem e, GeoDb db) {
        String n = e.typeName();
        b.append("  <").append(n).append(" id=\"").append(e.id).append("\" visible=\"").append(e.visible)
            .append("\" version=\"").append(e.version).append("\" changeset=\"").append(e.changeset)
            .append("\" timestamp=\"").append(ts(e.ts)).append("\" user=\"").append(esc(db.userName(e.uid)))
            .append("\" uid=\"").append(e.uid).append('"');
        if (e.type == 'n' && e.visible) b.append(" lat=\"").append(deg(e.lat)).append("\" lon=\"").append(deg(e.lon)).append('"');
        boolean empty = e.tags.isEmpty() && (e.type != 'w' || e.nodes.length == 0) && (e.type != 'r' || e.members.isEmpty());
        if (empty) { b.append("/>\n"); return; }
        b.append(">\n");
        if (e.type == 'w') for (long nd : e.nodes) b.append("    <nd ref=\"").append(nd).append("\"/>\n");
        if (e.type == 'r') for (Elem.Member m : e.members)
            b.append("    <member type=\"").append(Elem.typeName(m.type())).append("\" ref=\"").append(m.ref()).append("\" role=\"").append(esc(m.role())).append("\"/>\n");
        for (Map.Entry<String, String> t : e.tags.entrySet()) b.append("    <tag k=\"").append(esc(t.getKey())).append("\" v=\"").append(esc(t.getValue())).append("\"/>\n");
        b.append("  </").append(n).append(">\n");
    }

    static String xmlDoc(List<Elem> els, GeoDb db, double[] bounds) {
        StringBuilder b = new StringBuilder(HEAD).append(OSM_OPEN);
        if (bounds != null) b.append(String.format(Locale.ROOT, "  <bounds minlat=\"%.7f\" minlon=\"%.7f\" maxlat=\"%.7f\" maxlon=\"%.7f\"/>\n", bounds[1], bounds[0], bounds[3], bounds[2]));
        for (Elem e : els) xmlElem(b, e, db);
        return b.append("</osm>\n").toString();
    }

    static void jsonElem(StringBuilder b, Elem e, GeoDb db) {
        b.append("{\"type\":\"").append(e.typeName()).append("\",\"id\":").append(e.id);
        if (e.type == 'n' && e.visible) b.append(",\"lat\":").append(deg(e.lat)).append(",\"lon\":").append(deg(e.lon));
        b.append(",\"timestamp\":\"").append(ts(e.ts)).append("\",\"version\":").append(e.version).append(",\"changeset\":").append(e.changeset)
            .append(",\"user\":");
        Json.quote(b, db.userName(e.uid));
        b.append(",\"uid\":").append(e.uid);
        if (!e.visible) b.append(",\"visible\":false");
        if (e.type == 'w') { b.append(",\"nodes\":["); for (int i = 0; i < e.nodes.length; i++) { if (i > 0) b.append(','); b.append(e.nodes[i]); } b.append(']'); }
        if (e.type == 'r') {
            b.append(",\"members\":[");
            for (int i = 0; i < e.members.size(); i++) {
                Elem.Member m = e.members.get(i);
                if (i > 0) b.append(',');
                b.append("{\"type\":\"").append(Elem.typeName(m.type())).append("\",\"ref\":").append(m.ref()).append(",\"role\":");
                Json.quote(b, m.role());
                b.append('}');
            }
            b.append(']');
        }
        if (!e.tags.isEmpty()) {
            b.append(",\"tags\":{");
            boolean f = true;
            for (Map.Entry<String, String> t : e.tags.entrySet()) { if (!f) b.append(','); f = false; Json.quote(b, t.getKey()); b.append(':'); Json.quote(b, t.getValue()); }
            b.append('}');
        }
        b.append('}');
    }

    static String jsonDoc(List<Elem> els, GeoDb db, double[] bounds) {
        StringBuilder b = new StringBuilder("{\"version\":\"0.6\",\"generator\":\"" + Version.GENERATOR + "\",\"copyright\":\"Planet contributors\",\"attribution\":\"\",\"license\":\"\"");
        if (bounds != null) b.append(String.format(Locale.ROOT, ",\"bounds\":{\"minlat\":%.7f,\"minlon\":%.7f,\"maxlat\":%.7f,\"maxlon\":%.7f}", bounds[1], bounds[0], bounds[3], bounds[2]));
        b.append(",\"elements\":[");
        boolean f = true;
        for (Elem e : els) { if (!f) b.append(','); f = false; jsonElem(b, e, db); }
        return b.append("]}").toString();
    }

    static String diffXml(List<GeoDb.DiffEntry> d) {
        StringBuilder b = new StringBuilder(HEAD).append("<diffResult generator=\"" + Version.GENERATOR + "\" version=\"0.6\">\n");
        for (GeoDb.DiffEntry e : d) {
            b.append("  <").append(Elem.typeName(e.type())).append(" old_id=\"").append(e.oldId()).append('"');
            if (e.newId() != null) b.append(" new_id=\"").append(e.newId()).append("\" new_version=\"").append(e.newVersion()).append('"');
            b.append("/>\n");
        }
        return b.append("</diffResult>\n").toString();
    }

    static void changesetXml(StringBuilder b, GeoDb.Changeset c, GeoDb db, boolean tags) {
        b.append("  <changeset id=\"").append(c.id()).append("\" created_at=\"").append(ts(c.created())).append("\" open=\"").append(c.open()).append('"');
        if (c.closed() != null) b.append(" closed_at=\"").append(ts(c.closed())).append('"');
        b.append(" user=\"").append(esc(db.userName(c.uid()))).append("\" uid=\"").append(c.uid()).append("\" changes_count=\"").append(c.changes()).append('"');
        if (c.bbox() != null) b.append(String.format(Locale.ROOT, " min_lat=\"%s\" min_lon=\"%s\" max_lat=\"%s\" max_lon=\"%s\"", deg(c.bbox()[0]), deg(c.bbox()[1]), deg(c.bbox()[2]), deg(c.bbox()[3])));
        b.append(" comments_count=\"0\">\n");
        for (Map.Entry<String, String> t : c.tags().entrySet()) b.append("    <tag k=\"").append(esc(t.getKey())).append("\" v=\"").append(esc(t.getValue())).append("\"/>\n");
        b.append("  </changeset>\n");
    }

    static String changesetJson(GeoDb.Changeset c, GeoDb db) {
        StringBuilder b = new StringBuilder("{\"type\":\"changeset\",\"id\":").append(c.id()).append(",\"created_at\":\"").append(ts(c.created())).append("\",\"open\":").append(c.open());
        if (c.closed() != null) b.append(",\"closed_at\":\"").append(ts(c.closed())).append('"');
        b.append(",\"comments_count\":0,\"changes_count\":").append(c.changes()).append(",\"user\":");
        Json.quote(b, db.userName(c.uid()));
        b.append(",\"uid\":").append(c.uid());
        if (c.bbox() != null) b.append(",\"min_lat\":").append(deg(c.bbox()[0])).append(",\"min_lon\":").append(deg(c.bbox()[1])).append(",\"max_lat\":").append(deg(c.bbox()[2])).append(",\"max_lon\":").append(deg(c.bbox()[3]));
        b.append(",\"tags\":{");
        boolean f = true;
        for (Map.Entry<String, String> t : c.tags().entrySet()) { if (!f) b.append(','); f = false; Json.quote(b, t.getKey()); b.append(':'); Json.quote(b, t.getValue()); }
        return b.append("}}").toString();
    }
}
