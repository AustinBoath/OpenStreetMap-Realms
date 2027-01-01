package realms;

import org.h2.jdbcx.JdbcConnectionPool;
import org.w3c.dom.*;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The planet's geographic database: nodes, ways, relations, tags, full version history,
 * changesets and accounts, stored in an embedded H2 file. One instance per open planet.
 */
final class GeoDb implements AutoCloseable {
    static final int MAX_CHANGESET_ELEMENTS = 10_000;
    static final int MAX_WAY_NODES = 2_000;
    static final int MAX_MAP_NODES = 50_000;

    final Object writeLock = new Object();
    final AtomicLong dataVersion = new AtomicLong();
    final Map<Long, String> userNames = new ConcurrentHashMap<>();
    final List<java.util.function.Consumer<Dirty>> onChange = new CopyOnWriteArrayList<>();
    /** Bumped whenever anything that can affect coastlines changes, so the renderer only re-assembles them when needed. */
    final AtomicLong coastVersion = new AtomicLong();

    /** What a commit changed, so tile caches can drop only the affected tiles. Rects are {minLat,minLon,maxLat,maxLon} in 1e7 degrees. */
    static final class Dirty {
        boolean all;
        final List<int[]> rects = new ArrayList<>();

        void rect(int minLat, int minLon, int maxLat, int maxLon) { rects.add(new int[]{minLat, minLon, maxLat, maxLon}); }
    }

    static boolean isCoast(Map<String, String> tags) { return "coastline".equals(tags.get("natural")); }
    private final JdbcConnectionPool pool;
    private final AtomicLong[] next = {new AtomicLong(), new AtomicLong(), new AtomicLong()};
    private boolean closed;

    static String url(Path dbDir) {
        return "jdbc:h2:file:" + dbDir.toAbsolutePath().toString().replace('\\', '/') + "/geo;DB_CLOSE_ON_EXIT=FALSE;MAX_COMPACT_TIME=1500;AUTO_COMPACT_FILL_RATE=50";
    }

    GeoDb(Path dbDir) throws SQLException {
        String url = url(dbDir);
        pool = JdbcConnectionPool.create(url, "sa", "");
        pool.setMaxConnections(32);
        try (Connection c = conn(); Statement s = c.createStatement()) {
            for (String ddl : SCHEMA) s.execute(ddl);
            try (ResultSet rs = s.executeQuery("SELECT v FROM meta WHERE k='dataVersion'")) { dataVersion.set(rs.next() ? Long.parseLong(rs.getString(1)) : 0); }
            String[] tbl = {"nodes", "ways", "relations"};
            for (int i = 0; i < 3; i++)
                try (ResultSet rs = s.executeQuery("SELECT COALESCE(MAX(id),0) FROM " + tbl[i])) { rs.next(); next[i].set(rs.getLong(1)); }
            try (ResultSet rs = s.executeQuery("SELECT id,name FROM users")) { while (rs.next()) userNames.put(rs.getLong(1), rs.getString(2)); }
        } catch(SQLException | RuntimeException failure) {
            pool.dispose();
            throw failure;
        }
    }

    Connection conn() throws SQLException { return pool.getConnection(); }

    private static final String[] SCHEMA = {
        "CREATE TABLE IF NOT EXISTS mc_coasts(way_id BIGINT PRIMARY KEY, rx INT, rz INT, shape UUID)",
        "CREATE TABLE IF NOT EXISTS mc_generated(shape UUID PRIMARY KEY,way_id BIGINT)",
        "CREATE INDEX IF NOT EXISTS mc_generated_way ON mc_generated(way_id)",
        "CREATE INDEX IF NOT EXISTS mc_region ON mc_coasts(rx,rz)",
        "CREATE TABLE IF NOT EXISTS mc_roads(edge VARCHAR PRIMARY KEY)",
        "CREATE TABLE IF NOT EXISTS mc_chunks(filename VARCHAR PRIMARY KEY,cells VARBINARY(256))",
        "CREATE TABLE IF NOT EXISTS concept_imports(cs BIGINT PRIMARY KEY, bounds VARCHAR, imported_at BIGINT, attribution VARCHAR)",
        "CREATE TABLE IF NOT EXISTS concept_sources(kind CHAR(1), osm_id BIGINT, local_id BIGINT, cs BIGINT, snapshot VARCHAR, PRIMARY KEY(kind,osm_id), UNIQUE(kind,local_id))",
        "CREATE TABLE IF NOT EXISTS meta(k VARCHAR(100) PRIMARY KEY, v VARCHAR(1000))",
        "CREATE TABLE IF NOT EXISTS users(id BIGINT PRIMARY KEY, name VARCHAR(255) NOT NULL, salt VARCHAR(64), hash VARCHAR(128), role VARCHAR(20) NOT NULL, created BIGINT NOT NULL)",
        "CREATE TABLE IF NOT EXISTS tokens(token VARCHAR(80) PRIMARY KEY, uid BIGINT NOT NULL, created BIGINT NOT NULL)",
        "CREATE TABLE IF NOT EXISTS changesets(id BIGINT PRIMARY KEY, uid BIGINT NOT NULL, created BIGINT NOT NULL, closed BIGINT, open BOOLEAN NOT NULL, tags VARCHAR, minlat INT, minlon INT, maxlat INT, maxlon INT, changes INT DEFAULT 0 NOT NULL)",
        "CREATE TABLE IF NOT EXISTS nodes(id BIGINT PRIMARY KEY, version INT NOT NULL, changeset BIGINT NOT NULL, ts BIGINT NOT NULL, uid BIGINT NOT NULL, visible BOOLEAN NOT NULL, lat INT, lon INT, tags VARCHAR)",
        "CREATE INDEX IF NOT EXISTS nodes_ll ON nodes(lat, lon)",
        "CREATE TABLE IF NOT EXISTS ways(id BIGINT PRIMARY KEY, version INT NOT NULL, changeset BIGINT NOT NULL, ts BIGINT NOT NULL, uid BIGINT NOT NULL, visible BOOLEAN NOT NULL, tags VARCHAR, minlat INT, minlon INT, maxlat INT, maxlon INT)",
        "CREATE TABLE IF NOT EXISTS way_nodes(way_id BIGINT NOT NULL, seq INT NOT NULL, node_id BIGINT NOT NULL, PRIMARY KEY(way_id, seq))",
        "CREATE INDEX IF NOT EXISTS way_nodes_node ON way_nodes(node_id)",
        "CREATE TABLE IF NOT EXISTS relations(id BIGINT PRIMARY KEY, version INT NOT NULL, changeset BIGINT NOT NULL, ts BIGINT NOT NULL, uid BIGINT NOT NULL, visible BOOLEAN NOT NULL, tags VARCHAR)",
        "CREATE TABLE IF NOT EXISTS rel_members(rel_id BIGINT NOT NULL, seq INT NOT NULL, mtype CHAR(1) NOT NULL, ref BIGINT NOT NULL, role VARCHAR(255), PRIMARY KEY(rel_id, seq))",
        "CREATE INDEX IF NOT EXISTS rel_members_ref ON rel_members(mtype, ref)",
        "CREATE TABLE IF NOT EXISTS node_hist(id BIGINT NOT NULL, version INT NOT NULL, changeset BIGINT NOT NULL, ts BIGINT NOT NULL, uid BIGINT NOT NULL, visible BOOLEAN NOT NULL, lat INT, lon INT, tags VARCHAR, PRIMARY KEY(id, version))",
        "CREATE TABLE IF NOT EXISTS way_hist(id BIGINT NOT NULL, version INT NOT NULL, changeset BIGINT NOT NULL, ts BIGINT NOT NULL, uid BIGINT NOT NULL, visible BOOLEAN NOT NULL, tags VARCHAR, nodes VARCHAR, PRIMARY KEY(id, version))",
        "CREATE TABLE IF NOT EXISTS rel_hist(id BIGINT NOT NULL, version INT NOT NULL, changeset BIGINT NOT NULL, ts BIGINT NOT NULL, uid BIGINT NOT NULL, visible BOOLEAN NOT NULL, tags VARCHAR, members VARCHAR, PRIMARY KEY(id, version))",
    };

    // ------------------------------------------------------------------ encoding helpers
    static String encTags(Map<String, String> t) {
        if (t == null || t.isEmpty()) return "";
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : t.entrySet()) b.append(e.getKey()).append('\u0002').append(e.getValue()).append('\u0001');
        return b.toString();
    }

    static Map<String, String> decTags(String s) {
        Map<String, String> m = new LinkedHashMap<>();
        if (s == null || s.isEmpty()) return m;
        for (String kv : s.split("\u0001")) {
            if (kv.isEmpty()) continue;
            int i = kv.indexOf('\u0002');
            m.put(kv.substring(0, i), kv.substring(i + 1));
        }
        return m;
    }

    private static String encMembers(List<Elem.Member> l) {
        StringBuilder b = new StringBuilder();
        for (Elem.Member m : l) b.append(m.type()).append(':').append(m.ref()).append(':').append(m.role()).append('\u0001');
        return b.toString();
    }

    private static List<Elem.Member> decMembers(String s) {
        List<Elem.Member> l = new ArrayList<>();
        if (s == null || s.isEmpty()) return l;
        for (String p : s.split("\u0001")) {
            if (p.isEmpty()) continue;
            String[] x = p.split(":", 3);
            l.add(new Elem.Member(x[0].charAt(0), Long.parseLong(x[1]), x.length > 2 ? x[2] : ""));
        }
        return l;
    }

    private static String encNodes(long[] n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n.length; i++) { if (i > 0) b.append(','); b.append(n[i]); }
        return b.toString();
    }

    private static long[] decNodes(String s) {
        if (s == null || s.isEmpty()) return new long[0];
        String[] p = s.split(",");
        long[] r = new long[p.length];
        for (int i = 0; i < p.length; i++) r[i] = Long.parseLong(p[i]);
        return r;
    }

    private static Array arr(Connection c, Collection<Long> ids) throws SQLException { return c.createArrayOf("BIGINT", ids.toArray(new Long[0])); }

    String userName(long uid) {
        if (uid == 0) return "guest";
        return userNames.getOrDefault(uid, "user" + uid);
    }

    // ------------------------------------------------------------------ changesets
    record Changeset(long id, long uid, long created, Long closed, boolean open, Map<String, String> tags, int[] bbox, int changes) {}

    long createChangeset(long uid, Map<String, String> tags) throws SQLException {
        synchronized (writeLock) {
            try (Connection c = conn()) {
                long id;
                try (ResultSet rs = c.createStatement().executeQuery("SELECT COALESCE(MAX(id),0)+1 FROM changesets")) { rs.next(); id = rs.getLong(1); }
                try (PreparedStatement p = c.prepareStatement("INSERT INTO changesets(id,uid,created,open,tags,changes) VALUES(?,?,?,TRUE,?,0)")) {
                    p.setLong(1, id); p.setLong(2, uid); p.setLong(3, now()); p.setString(4, encTags(tags));
                    p.executeUpdate();
                }
                return id;
            }
        }
    }

    Changeset changeset(long id) throws SQLException {
        try (Connection c = conn(); PreparedStatement q = c.prepareStatement("SELECT id,uid,created,closed,open,tags,minlat,minlon,maxlat,maxlon,changes FROM changesets WHERE id=?")) {
            q.setLong(1, id);
            ResultSet rs = q.executeQuery();
            if (!rs.next()) return null;
            return csFrom(rs);
        }
    }

    List<Changeset> changesetsByUser(long uid, int limit) throws SQLException {
        List<Changeset> l = new ArrayList<>();
        try (Connection c = conn(); PreparedStatement q = c.prepareStatement("SELECT id,uid,created,closed,open,tags,minlat,minlon,maxlat,maxlon,changes FROM changesets WHERE uid=? ORDER BY id DESC LIMIT ?")) {
            q.setLong(1, uid); q.setInt(2, limit);
            ResultSet rs = q.executeQuery();
            while (rs.next()) l.add(csFrom(rs));
        }
        return l;
    }

    private static Changeset csFrom(ResultSet rs) throws SQLException {
        int[] bb = null;
        rs.getInt(7);
        if (!rs.wasNull()) bb = new int[]{rs.getInt(7), rs.getInt(8), rs.getInt(9), rs.getInt(10)};
        long closed = rs.getLong(4);
        return new Changeset(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.wasNull() ? null : closed, rs.getBoolean(5), decTags(rs.getString(6)), bb, rs.getInt(11));
    }

    void updateChangesetTags(long id, long uid, Map<String, String> tags) throws SQLException {
        synchronized (writeLock) {
            Changeset cs = requireOpen(id, uid);
            try (Connection c = conn(); PreparedStatement p = c.prepareStatement("UPDATE changesets SET tags=? WHERE id=?")) {
                p.setString(1, encTags(tags)); p.setLong(2, cs.id()); p.executeUpdate();
            }
        }
    }

    void closeChangeset(long id, long uid) throws SQLException {
        synchronized (writeLock) {
            requireOpen(id, uid);
            try (Connection c = conn(); PreparedStatement p = c.prepareStatement("UPDATE changesets SET open=FALSE, closed=? WHERE id=?")) {
                p.setLong(1, now()); p.setLong(2, id); p.executeUpdate();
            }
        }
    }

    private Changeset requireOpen(long id, long uid) throws SQLException {
        Changeset cs = changeset(id);
        if (cs == null) throw new ApiError(404, "Changeset " + id + " not found");
        if (cs.uid() != uid) throw new ApiError(409, "The user doesn't own that changeset");
        if (!cs.open()) throw new ApiError(409, "The changeset " + id + " was closed at " + java.time.Instant.ofEpochSecond(cs.closed() == null ? 0 : cs.closed()));
        return cs;
    }

    private static long now() { return System.currentTimeMillis() / 1000; }

    // ------------------------------------------------------------------ reading
    private static final String NODE_COLS = "id,version,changeset,ts,uid,visible,lat,lon,tags";

    private Elem nodeFrom(ResultSet rs) throws SQLException {
        Elem e = new Elem();
        e.type = 'n'; e.id = rs.getLong(1); e.version = rs.getInt(2); e.changeset = rs.getLong(3); e.ts = rs.getLong(4);
        e.uid = rs.getLong(5); e.visible = rs.getBoolean(6); e.lat = rs.getInt(7); e.lon = rs.getInt(8); e.tags = decTags(rs.getString(9));
        return e;
    }

    private Elem metaFrom(ResultSet rs, char type) throws SQLException {
        Elem e = new Elem();
        e.type = type; e.id = rs.getLong(1); e.version = rs.getInt(2); e.changeset = rs.getLong(3); e.ts = rs.getLong(4);
        e.uid = rs.getLong(5); e.visible = rs.getBoolean(6); e.tags = decTags(rs.getString(7));
        return e;
    }

    List<Elem> nodes(Collection<Long> ids) throws SQLException {
        List<Elem> out = new ArrayList<>();
        if (ids.isEmpty()) return out;
        try (Connection c = conn(); PreparedStatement q = c.prepareStatement("SELECT " + NODE_COLS + " FROM nodes WHERE id = ANY(?) ORDER BY id")) {
            q.setArray(1, arr(c, ids));
            ResultSet rs = q.executeQuery();
            while (rs.next()) out.add(nodeFrom(rs));
        }
        return out;
    }

    List<Elem> ways(Collection<Long> ids) throws SQLException {
        List<Elem> out = new ArrayList<>();
        if (ids.isEmpty()) return out;
        Map<Long, Elem> byId = new LinkedHashMap<>();
        try (Connection c = conn()) {
            try (PreparedStatement q = c.prepareStatement("SELECT id,version,changeset,ts,uid,visible,tags FROM ways WHERE id = ANY(?) ORDER BY id")) {
                q.setArray(1, arr(c, ids));
                ResultSet rs = q.executeQuery();
                while (rs.next()) { Elem e = metaFrom(rs, 'w'); byId.put(e.id, e); }
            }
            Map<Long, List<Long>> nd = new HashMap<>();
            try (PreparedStatement q = c.prepareStatement("SELECT way_id,node_id FROM way_nodes WHERE way_id = ANY(?) ORDER BY way_id, seq")) {
                q.setArray(1, arr(c, byId.keySet()));
                ResultSet rs = q.executeQuery();
                while (rs.next()) nd.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getLong(2));
            }
            for (Elem e : byId.values()) e.nodes = nd.getOrDefault(e.id, List.of()).stream().mapToLong(Long::longValue).toArray();
        }
        out.addAll(byId.values());
        return out;
    }

    List<Elem> relations(Collection<Long> ids) throws SQLException {
        List<Elem> out = new ArrayList<>();
        if (ids.isEmpty()) return out;
        Map<Long, Elem> byId = new LinkedHashMap<>();
        try (Connection c = conn()) {
            try (PreparedStatement q = c.prepareStatement("SELECT id,version,changeset,ts,uid,visible,tags FROM relations WHERE id = ANY(?) ORDER BY id")) {
                q.setArray(1, arr(c, ids));
                ResultSet rs = q.executeQuery();
                while (rs.next()) { Elem e = metaFrom(rs, 'r'); byId.put(e.id, e); }
            }
            try (PreparedStatement q = c.prepareStatement("SELECT rel_id,mtype,ref,role FROM rel_members WHERE rel_id = ANY(?) ORDER BY rel_id, seq")) {
                q.setArray(1, arr(c, byId.keySet()));
                ResultSet rs = q.executeQuery();
                while (rs.next()) byId.get(rs.getLong(1)).members.add(new Elem.Member(rs.getString(2).charAt(0), rs.getLong(3), rs.getString(4) == null ? "" : rs.getString(4)));
            }
        }
        out.addAll(byId.values());
        return out;
    }

    Elem get(char type, long id) throws SQLException {
        List<Elem> l = type == 'n' ? nodes(List.of(id)) : type == 'w' ? ways(List.of(id)) : relations(List.of(id));
        return l.isEmpty() ? null : l.get(0);
    }

    List<Elem> history(char type, long id) throws SQLException {
        List<Elem> out = new ArrayList<>();
        try (Connection c = conn()) {
            String sql = type == 'n' ? "SELECT id,version,changeset,ts,uid,visible,lat,lon,tags FROM node_hist WHERE id=? ORDER BY version"
                : type == 'w' ? "SELECT id,version,changeset,ts,uid,visible,tags,nodes FROM way_hist WHERE id=? ORDER BY version"
                : "SELECT id,version,changeset,ts,uid,visible,tags,members FROM rel_hist WHERE id=? ORDER BY version";
            try (PreparedStatement q = c.prepareStatement(sql)) {
                q.setLong(1, id);
                ResultSet rs = q.executeQuery();
                while (rs.next()) {
                    if (type == 'n') out.add(nodeFrom(rs));
                    else {
                        Elem e = metaFrom(rs, type);
                        if (type == 'w') e.nodes = decNodes(rs.getString(8)); else e.members = decMembers(rs.getString(8));
                        out.add(e);
                    }
                }
            }
        }
        if(out.isEmpty()&&type!='r'){
            Elem first=get(type,id);
            if(first!=null&&first.version==1)out.add(first);
        }
        return out;
    }

    /** Ways (visible) that use this node. */
    List<Long> waysUsingNode(long nodeId) throws SQLException {
        List<Long> l = new ArrayList<>();
        try (Connection c = conn(); PreparedStatement q = c.prepareStatement("SELECT DISTINCT wn.way_id FROM way_nodes wn JOIN ways w ON w.id=wn.way_id WHERE wn.node_id=? AND w.visible ORDER BY 1")) {
            q.setLong(1, nodeId);
            ResultSet rs = q.executeQuery();
            while (rs.next()) l.add(rs.getLong(1));
        }
        return l;
    }

    List<Long> relationsUsing(char type, long id) throws SQLException {
        List<Long> l = new ArrayList<>();
        try (Connection c = conn(); PreparedStatement q = c.prepareStatement("SELECT DISTINCT m.rel_id FROM rel_members m JOIN relations r ON r.id=m.rel_id WHERE m.mtype=? AND m.ref=? AND r.visible ORDER BY 1")) {
            q.setString(1, String.valueOf(type)); q.setLong(2, id);
            ResultSet rs = q.executeQuery();
            while (rs.next()) l.add(rs.getLong(1));
        }
        return l;
    }

    /** The OSM "map call": everything touching a bounding box. */
    List<Elem> map(double minLon, double minLat, double maxLon, double maxLat) throws SQLException {
        int a = (int) Math.round(minLat * 1e7), b = (int) Math.round(maxLat * 1e7), l = (int) Math.round(minLon * 1e7), r = (int) Math.round(maxLon * 1e7);
        List<Elem> out = new ArrayList<>();
        try (Connection c = conn()) {
            Map<Long, Elem> nodes = new TreeMap<>();
            try (PreparedStatement q = c.prepareStatement("SELECT " + NODE_COLS + " FROM nodes WHERE visible AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?")) {
                q.setInt(1, a); q.setInt(2, b); q.setInt(3, l); q.setInt(4, r);
                ResultSet rs = q.executeQuery();
                while (rs.next()) {
                    Elem e = nodeFrom(rs);
                    nodes.put(e.id, e);
                    if (nodes.size() > MAX_MAP_NODES) throw new ApiError(400, "You requested too many nodes (limit is " + MAX_MAP_NODES + "). Either request a smaller area, or use planet.osm");
                }
            }
            Set<Long> wayIds = new TreeSet<>();
            try (PreparedStatement q = c.prepareStatement("SELECT DISTINCT wn.way_id FROM way_nodes wn JOIN nodes n ON n.id=wn.node_id JOIN ways w ON w.id=wn.way_id WHERE n.visible AND w.visible AND n.lat BETWEEN ? AND ? AND n.lon BETWEEN ? AND ?")) {
                q.setInt(1, a); q.setInt(2, b); q.setInt(3, l); q.setInt(4, r);
                ResultSet rs = q.executeQuery();
                while (rs.next()) wayIds.add(rs.getLong(1));
            }
            List<Elem> ways = ways(wayIds);
            Set<Long> extra = new TreeSet<>();
            for (Elem w : ways) for (long n : w.nodes) if (!nodes.containsKey(n)) extra.add(n);
            for (Elem n : nodes(extra)) if (n.visible) nodes.put(n.id, n);
            Set<Long> relIds = new TreeSet<>();
            if (!nodes.isEmpty() || !wayIds.isEmpty()) {
                try (PreparedStatement q = c.prepareStatement("SELECT DISTINCT m.rel_id FROM rel_members m JOIN relations r ON r.id=m.rel_id WHERE r.visible AND ((m.mtype='n' AND m.ref = ANY(?)) OR (m.mtype='w' AND m.ref = ANY(?)))")) {
                    q.setArray(1, arr(c, nodes.keySet())); q.setArray(2, arr(c, wayIds));
                    ResultSet rs = q.executeQuery();
                    while (rs.next()) relIds.add(rs.getLong(1));
                }
            }
            out.addAll(nodes.values());
            out.addAll(ways);
            out.addAll(relations(relIds));
        }
        return out;
    }

    // ------------------------------------------------------------------ render support
    record WayInfo(long id, int minLat, int minLon, int maxLat, int maxLon, Map<String, String> tags) {}

    record RelInfo(long id, Map<String, String> tags, List<Elem.Member> members) {}

    List<WayInfo> wayIndex() throws SQLException {
        List<WayInfo> l = new ArrayList<>();
        try (Connection c = conn(); ResultSet rs = c.createStatement().executeQuery("SELECT id,minlat,minlon,maxlat,maxlon,tags FROM ways WHERE visible AND minlat IS NOT NULL")) {
            while (rs.next()) l.add(new WayInfo(rs.getLong(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), decTags(rs.getString(6))));
        }
        return l;
    }

    List<RelInfo> styleRelations() throws SQLException {
        List<RelInfo> l = new ArrayList<>();
        try (Connection c = conn()) {
            Map<Long, RelInfo> m = new LinkedHashMap<>();
            try (ResultSet rs = c.createStatement().executeQuery("SELECT id,tags FROM relations WHERE visible AND (tags LIKE '%type\u0002multipolygon%' OR tags LIKE '%type\u0002boundary%')")) {
                while (rs.next()) m.put(rs.getLong(1), new RelInfo(rs.getLong(1), decTags(rs.getString(2)), new ArrayList<>()));
            }
            if (!m.isEmpty()) {
                try (PreparedStatement q = c.prepareStatement("SELECT rel_id,mtype,ref,role FROM rel_members WHERE rel_id = ANY(?) AND mtype='w' ORDER BY rel_id, seq")) {
                    q.setArray(1, arr(c, m.keySet()));
                    ResultSet rs = q.executeQuery();
                    while (rs.next()) m.get(rs.getLong(1)).members().add(new Elem.Member('w', rs.getLong(3), rs.getString(4) == null ? "" : rs.getString(4)));
                }
            }
            l.addAll(m.values());
        }
        return l;
    }

    List<Elem> taggedNodesIn(int minLat, int maxLat, int minLon, int maxLon) throws SQLException {
        List<Elem> l = new ArrayList<>();
        try (Connection c = conn(); PreparedStatement q = c.prepareStatement("SELECT " + NODE_COLS + " FROM nodes WHERE visible AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? AND tags <> ''")) {
            q.setInt(1, minLat); q.setInt(2, maxLat); q.setInt(3, minLon); q.setInt(4, maxLon);
            ResultSet rs = q.executeQuery();
            while (rs.next()) l.add(nodeFrom(rs));
        }
        return l;
    }

    /** way id -> flat [lat,lon,lat,lon...] in order. */
    Map<Long, int[]> wayGeometries(Collection<Long> wayIds) throws SQLException {
        Map<Long, List<int[]>> tmp = new HashMap<>();
        if (!wayIds.isEmpty()) {
            try (Connection c = conn(); PreparedStatement q = c.prepareStatement("SELECT wn.way_id, n.lat, n.lon FROM way_nodes wn JOIN nodes n ON n.id=wn.node_id WHERE wn.way_id = ANY(?) AND n.visible ORDER BY wn.way_id, wn.seq")) {
                q.setArray(1, arr(c, wayIds));
                ResultSet rs = q.executeQuery();
                while (rs.next()) tmp.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new int[]{rs.getInt(2), rs.getInt(3)});
            }
        }
        Map<Long, int[]> out = new HashMap<>();
        for (Map.Entry<Long, List<int[]>> e : tmp.entrySet()) {
            int[] f = new int[e.getValue().size() * 2];
            int i = 0;
            for (int[] p : e.getValue()) { f[i++] = p[0]; f[i++] = p[1]; }
            out.put(e.getKey(), f);
        }
        return out;
    }

    Map<String, Long> stats() throws SQLException {
        Map<String, Long> m = new LinkedHashMap<>();
        try (Connection c = conn(); Statement s = c.createStatement()) {
            String[][] q = {{"nodes", "SELECT COUNT(*) FROM nodes WHERE visible"}, {"ways", "SELECT COUNT(*) FROM ways WHERE visible"},
                {"relations", "SELECT COUNT(*) FROM relations WHERE visible"}, {"changesets", "SELECT COUNT(*) FROM changesets"}, {"users", "SELECT COUNT(*) FROM users"}};
            for (String[] x : q) try (ResultSet rs = s.executeQuery(x[1])) { rs.next(); m.put(x[0], rs.getLong(1)); }
        }
        return m;
    }

    // ------------------------------------------------------------------ writing: diff upload
    record DiffEntry(char type, long oldId, Long newId, Integer newVersion) {}

    private static final class Change {
        char action; boolean ifUnused; Elem e; long oldId;
    }

    static DocumentBuilderFactory secureXml() {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            return f;
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static Document parseXml(String xml) {
        try { return secureXml().newDocumentBuilder().parse(new InputSource(new StringReader(xml))); }
        catch (Exception e) { throw new ApiError(400, "Cannot parse XML: " + e.getMessage()); }
    }

    private static Elem parseElem(org.w3c.dom.Element x) {
        Elem e = new Elem();
        e.type = Elem.typeChar(x.getTagName());
        try {
            e.id = x.hasAttribute("id") ? Long.parseLong(x.getAttribute("id")) : 0;
            e.version = x.hasAttribute("version") ? Integer.parseInt(x.getAttribute("version")) : 0;
            e.changeset = x.hasAttribute("changeset") ? Long.parseLong(x.getAttribute("changeset")) : 0;
            if (e.type == 'n') {
                if (x.hasAttribute("lat") && x.hasAttribute("lon")) {
                    double la = Double.parseDouble(x.getAttribute("lat")), lo = Double.parseDouble(x.getAttribute("lon"));
                    if (la < -90 || la > 90 || lo < -180 || lo > 180) throw new ApiError(400, "Node " + e.id + " is outside the world: lat=" + la + " lon=" + lo);
                    e.lat = (int) Math.round(la * 1e7); e.lon = (int) Math.round(lo * 1e7); e.hasLoc = true;
                }
            }
        } catch (NumberFormatException ex) { throw new ApiError(400, "Bad number in <" + x.getTagName() + ">: " + ex.getMessage()); }
        List<Long> nd = new ArrayList<>();
        for (Node n = x.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof org.w3c.dom.Element)) continue;
            org.w3c.dom.Element c = (org.w3c.dom.Element) n;
            switch (c.getTagName()) {
                case "tag": {
                    String k = c.getAttribute("k"), v = c.getAttribute("v");
                    if (k.length() > 255 || v.length() > 255) throw new ApiError(400, "Tag on " + e.typeName() + " " + e.id + " is longer than 255 characters");
                    if (e.tags.put(k, v) != null) throw new ApiError(400, "Element " + e.typeName() + " " + e.id + " has duplicate tags with key " + k);
                    break;
                }
                case "nd": nd.add(Long.parseLong(c.getAttribute("ref"))); break;
                case "member": e.members.add(new Elem.Member(Elem.typeChar(c.getAttribute("type")), Long.parseLong(c.getAttribute("ref")), c.getAttribute("role"))); break;
                default: break;
            }
        }
        if (e.type == 'w') {
            if (nd.size() > MAX_WAY_NODES) throw new ApiError(400, "You tried to add " + nd.size() + " nodes to way " + e.id + ", however only " + MAX_WAY_NODES + " are allowed");
            e.nodes = nd.stream().mapToLong(Long::longValue).toArray();
        }
        return e;
    }

    private static List<Change> parseOsmChange(String xml) {
        Document d = parseXml(xml);
        org.w3c.dom.Element root = d.getDocumentElement();
        if (!"osmChange".equals(root.getTagName())) throw new ApiError(400, "Root element must be <osmChange>");
        List<Change> out = new ArrayList<>();
        for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof org.w3c.dom.Element)) continue;
            org.w3c.dom.Element act = (org.w3c.dom.Element) n;
            String a = act.getTagName();
            if (!a.equals("create") && !a.equals("modify") && !a.equals("delete")) throw new ApiError(400, "Unknown action " + a + ", choices are create, modify, delete");
            for (Node m = act.getFirstChild(); m != null; m = m.getNextSibling()) {
                if (!(m instanceof org.w3c.dom.Element)) continue;
                Change ch = new Change();
                ch.action = a.charAt(0);
                ch.ifUnused = act.hasAttribute("if-unused");
                ch.e = parseElem((org.w3c.dom.Element) m);
                ch.oldId = ch.e.id;
                out.add(ch);
            }
        }
        // process deletes last, relations first, then ways, then nodes - so "still in use" checks see the final structure
        List<Change> ordered = new ArrayList<>();
        for (Change c : out) if (c.action != 'd') ordered.add(c);
        List<Change> dels = new ArrayList<>();
        for (Change c : out) if (c.action == 'd') dels.add(c);
        dels.sort(Comparator.comparingInt(c -> c.e.type == 'r' ? 0 : c.e.type == 'w' ? 1 : 2));
        ordered.addAll(dels);
        return ordered;
    }

    List<DiffEntry> upload(long csId, long uid, String xml) throws SQLException {
        List<Change> changes = parseOsmChange(xml);
        synchronized (writeLock) {
            try (Connection c = conn()) {
                c.setAutoCommit(false);
                try {
                    Changeset cs = requireOpen(csId, uid);
                    if (cs.changes() + changes.size() > MAX_CHANGESET_ELEMENTS)
                        throw new ApiError(409, "Changeset " + csId + " would exceed the limit of " + MAX_CHANGESET_ELEMENTS + " changes");
                    Dirty dirty = new Dirty();
                    List<DiffEntry> result = apply(c, changes, csId, uid, dirty);
                    long v = dataVersion.get() + 1;
                    try (PreparedStatement p = c.prepareStatement("MERGE INTO meta(k,v) KEY(k) VALUES('dataVersion',?)")) { p.setString(1, String.valueOf(v)); p.executeUpdate(); }
                    c.commit();
                    dataVersion.set(v);
                    fire(dirty);
                    return result;
                } catch (Exception e) {
                    c.rollback();
                    if (e instanceof RuntimeException) throw (RuntimeException) e;
                    throw (SQLException) e;
                }
            }
        }
    }

    void fire(Dirty d) { for (java.util.function.Consumer<Dirty> r : onChange) { try { r.accept(d); } catch (Exception ignored) {} } }

    private List<DiffEntry> apply(Connection c, List<Change> changes, long csId, long uid, Dirty dirty) throws SQLException {
        boolean[] coast = {false};
        List<DiffEntry> res = new ArrayList<>();
        long ts = now();
        List<Map<Long, Long>> idMap = List.of(new HashMap<>(), new HashMap<>(), new HashMap<>());
        Set<Long> touchedWays = new TreeSet<>(), movedNodes = new TreeSet<>();
        int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE}; // minlat minlon maxlat maxlon
        for (Change ch : changes) {
            Elem e = ch.e;
            int ti = e.type == 'n' ? 0 : e.type == 'w' ? 1 : 2;
            String name = e.typeName();
            if (ch.action != 'd' && e.type == 'n' && !e.hasLoc) throw new ApiError(400, "Node " + ch.oldId + " is missing lat/lon");
            switch (ch.action) {
                case 'c': {
                    long id = next[ti].incrementAndGet();
                    idMap.get(ti).put(ch.oldId, id);
                    e.id = id; e.version = 1; e.changeset = csId; e.ts = ts; e.uid = uid;
                    resolveRefs(c, e, idMap, ch.oldId);
                    insertCurrent(c, e);
                    insertHistory(c, e);
                    if (e.type == 'n') { grow(box, e.lat, e.lon); dirty.rect(e.lat, e.lon, e.lat, e.lon); }
                    if (e.type == 'w') { touchedWays.add(id); if (isCoast(e.tags)) coast[0] = true; }
                    if (e.type == 'r') dirty.all = true;
                    res.add(new DiffEntry(e.type, ch.oldId, id, 1));
                    break;
                }
                case 'm': {
                    Elem cur = get(e.type, e.id);
                    if (cur == null) throw new ApiError(404, "The " + name + " with the id " + e.id + " was not found");
                    if (!cur.visible) throw new ApiError(410, "The " + name + " with the id " + e.id + " has already been deleted");
                    if (e.version != cur.version) throw new ApiError(409, "Version mismatch: Provided " + e.version + ", server had: " + cur.version + " of " + name + " " + e.id);
                    if (e.changeset != 0 && e.changeset != csId) throw new ApiError(409, "Changeset mismatch: Provided " + e.changeset + ", server had: " + csId + " of " + name + " " + e.id);
                    e.version = cur.version + 1; e.changeset = csId; e.ts = ts; e.uid = uid;
                    resolveRefs(c, e, idMap, ch.oldId);
                    baseline(c,cur);
                    updateCurrent(c, e);
                    insertHistory(c, e);
                    if (e.type == 'n') { grow(box, cur.lat, cur.lon); grow(box, e.lat, e.lon); dirty.rect(cur.lat, cur.lon, cur.lat, cur.lon); dirty.rect(e.lat, e.lon, e.lat, e.lon); if (cur.lat != e.lat || cur.lon != e.lon) movedNodes.add(e.id); }
                    if (e.type == 'w') { touchedWays.add(e.id); if (isCoast(cur.tags) || isCoast(e.tags)) coast[0] = true; }
                    if (e.type == 'r') dirty.all = true;
                    res.add(new DiffEntry(e.type, ch.oldId, e.id, e.version));
                    break;
                }
                default: { // delete
                    Elem cur = get(e.type, e.id);
                    if (cur == null) throw new ApiError(404, "The " + name + " with the id " + e.id + " was not found");
                    if (!cur.visible) {
                        if (ch.ifUnused) { res.add(new DiffEntry(e.type, e.id, e.id, cur.version)); break; }
                        throw new ApiError(410, "The " + name + " with the id " + e.id + " has already been deleted");
                    }
                    if (e.version != cur.version) throw new ApiError(409, "Version mismatch: Provided " + e.version + ", server had: " + cur.version + " of " + name + " " + e.id);
                    String used = usedBy(c, cur);
                    if (used != null) {
                        if (ch.ifUnused) { res.add(new DiffEntry(e.type, e.id, e.id, cur.version)); break; }
                        throw new ApiError(412, "Precondition failed: " + name.substring(0, 1).toUpperCase() + name.substring(1) + " " + e.id + " is still used by " + used);
                    }
                    if (cur.type == 'n') { grow(box, cur.lat, cur.lon); dirty.rect(cur.lat, cur.lon, cur.lat, cur.lon); }
                    if (cur.type == 'w') { addWayBoxes(c, List.of(cur.id), dirty); if (isCoast(cur.tags)) coast[0] = true; }
                    if (cur.type == 'r') dirty.all = true;
                    Elem del = new Elem();
                    del.type = cur.type; del.id = cur.id; del.version = cur.version + 1; del.changeset = csId; del.ts = ts; del.uid = uid; del.visible = false;
                    baseline(c,cur);
                    markDeleted(c, del);
                    insertHistory(c, del);
                    res.add(new DiffEntry(e.type, ch.oldId, null, null));
                }
            }
        }
        // ways whose geometry changed need a fresh bounding box
        if (!movedNodes.isEmpty()) {
            try (PreparedStatement q = c.prepareStatement("SELECT DISTINCT way_id FROM way_nodes WHERE node_id = ANY(?)")) {
                q.setArray(1, arr(c, movedNodes));
                ResultSet rs = q.executeQuery();
                while (rs.next()) touchedWays.add(rs.getLong(1));
            }
        }
        addWayBoxes(c, touchedWays, dirty);          // where those ways used to be
        recomputeBoxes(c, touchedWays);
        addWayBoxes(c, touchedWays, dirty);          // where they are now
        if (!touchedWays.isEmpty()) {
            try (PreparedStatement q = c.prepareStatement("SELECT 1 FROM rel_members WHERE mtype='w' AND ref = ANY(?) LIMIT 1")) {
                q.setArray(1, arr(c, touchedWays));
                if (q.executeQuery().next()) dirty.all = true;      // part of a multipolygon/boundary: its fill can change far from the way
            }
            try (PreparedStatement q = c.prepareStatement("SELECT 1 FROM ways WHERE id = ANY(?) AND tags LIKE '%natural\u0002coastline%' LIMIT 1")) {
                q.setArray(1, arr(c, touchedWays));
                if (q.executeQuery().next()) coast[0] = true;
            }
        }
        if (coast[0]) { coastVersion.incrementAndGet(); dirty.all = true; }
        try (PreparedStatement p = c.prepareStatement("UPDATE changesets SET changes = changes + ?, minlat = LEAST(COALESCE(minlat, ?), ?), minlon = LEAST(COALESCE(minlon, ?), ?), maxlat = GREATEST(COALESCE(maxlat, ?), ?), maxlon = GREATEST(COALESCE(maxlon, ?), ?) WHERE id = ?")) {
            boolean has = box[0] != Integer.MAX_VALUE;
            p.setInt(1, changes.size());
            int[] v = has ? new int[]{box[0], box[0], box[1], box[1], box[2], box[2], box[3], box[3]} : null;
            for (int i = 0; i < 8; i++) { if (has) p.setInt(2 + i, v[i]); else p.setNull(2 + i, Types.INTEGER); }
            p.setLong(10, csId);
            p.executeUpdate();
        }
        return res;
    }

    private static void grow(int[] b, int lat, int lon) {
        b[0] = Math.min(b[0], lat); b[1] = Math.min(b[1], lon); b[2] = Math.max(b[2], lat); b[3] = Math.max(b[3], lon);
    }

    /** Rewrites placeholder (negative) ids to real ids and checks that referenced elements exist and are visible. */
    private void resolveRefs(Connection c, Elem e, List<Map<Long, Long>> idMap, long oldId) throws SQLException {
        if (e.type == 'w') {
            long[] n = e.nodes.clone();
            for (int i = 0; i < n.length; i++) if (n[i] < 0) {
                Long r = idMap.get(0).get(n[i]);
                if (r == null) throw new ApiError(400, "Placeholder node not found for reference " + n[i] + " in way " + oldId);
                n[i] = r;
            }
            if (n.length < 1) throw new ApiError(400, "Cannot save way " + oldId + " with no nodes.");
            Set<Long> want = new TreeSet<>();
            for (long x : n) want.add(x);
            Set<Long> have = new TreeSet<>();
            try (PreparedStatement q = c.prepareStatement("SELECT id FROM nodes WHERE visible AND id = ANY(?)")) {
                q.setArray(1, arr(c, want));
                ResultSet rs = q.executeQuery();
                while (rs.next()) have.add(rs.getLong(1));
            }
            want.removeAll(have);
            if (!want.isEmpty()) throw new ApiError(412, "Precondition failed: Way " + oldId + " requires the nodes with id in " + want + ", which either do not exist, or are not visible.");
            e.nodes = n;
        } else if (e.type == 'r') {
            List<Elem.Member> fixed = new ArrayList<>();
            for (Elem.Member m : e.members) {
                long ref = m.ref();
                if (ref < 0) {
                    Long r = idMap.get(m.type() == 'n' ? 0 : m.type() == 'w' ? 1 : 2).get(ref);
                    if (r == null) throw new ApiError(400, "Placeholder " + Elem.typeName(m.type()) + " not found for reference " + ref + " in relation " + oldId);
                    ref = r;
                }
                String tbl = m.type() == 'n' ? "nodes" : m.type() == 'w' ? "ways" : "relations";
                try (PreparedStatement q = c.prepareStatement("SELECT visible FROM " + tbl + " WHERE id=?")) {
                    q.setLong(1, ref);
                    ResultSet rs = q.executeQuery();
                    if (!rs.next() || !rs.getBoolean(1)) throw new ApiError(412, "Precondition failed: Relation " + oldId + " cannot be saved due to " + Elem.typeName(m.type()) + " with id " + ref);
                }
                fixed.add(new Elem.Member(m.type(), ref, m.role()));
            }
            e.members = fixed;
        }
    }

    private String usedBy(Connection c, Elem cur) throws SQLException {
        if (cur.type == 'n') {
            try (PreparedStatement q = c.prepareStatement("SELECT DISTINCT wn.way_id FROM way_nodes wn JOIN ways w ON w.id=wn.way_id WHERE wn.node_id=? AND w.visible")) {
                q.setLong(1, cur.id);
                ResultSet rs = q.executeQuery();
                List<Long> l = new ArrayList<>();
                while (rs.next()) l.add(rs.getLong(1));
                if (!l.isEmpty()) return "ways " + l;
            }
        }
        try (PreparedStatement q = c.prepareStatement("SELECT DISTINCT m.rel_id FROM rel_members m JOIN relations r ON r.id=m.rel_id WHERE m.mtype=? AND m.ref=? AND r.visible")) {
            q.setString(1, String.valueOf(cur.type)); q.setLong(2, cur.id);
            ResultSet rs = q.executeQuery();
            List<Long> l = new ArrayList<>();
            while (rs.next()) l.add(rs.getLong(1));
            if (!l.isEmpty()) return "relations " + l;
        }
        return null;
    }

    private void insertCurrent(Connection c, Elem e) throws SQLException {
        if (e.type == 'n') {
            try (PreparedStatement p = c.prepareStatement("INSERT INTO nodes(" + NODE_COLS + ") VALUES(?,?,?,?,?,?,?,?,?)")) {
                bindNode(p, e); p.executeUpdate();
            }
        } else {
            String tbl = e.type == 'w' ? "ways" : "relations";
            try (PreparedStatement p = c.prepareStatement("INSERT INTO " + tbl + "(id,version,changeset,ts,uid,visible,tags) VALUES(?,?,?,?,?,?,?)")) {
                bindMeta(p, e); p.executeUpdate();
            }
            writeChildren(c, e);
        }
    }

    private void updateCurrent(Connection c, Elem e) throws SQLException {
        if (e.type == 'n') {
            try (PreparedStatement p = c.prepareStatement("UPDATE nodes SET version=?,changeset=?,ts=?,uid=?,visible=?,lat=?,lon=?,tags=? WHERE id=?")) {
                p.setInt(1, e.version); p.setLong(2, e.changeset); p.setLong(3, e.ts); p.setLong(4, e.uid); p.setBoolean(5, true);
                p.setInt(6, e.lat); p.setInt(7, e.lon); p.setString(8, encTags(e.tags)); p.setLong(9, e.id);
                p.executeUpdate();
            }
        } else {
            String tbl = e.type == 'w' ? "ways" : "relations";
            try (PreparedStatement p = c.prepareStatement("UPDATE " + tbl + " SET version=?,changeset=?,ts=?,uid=?,visible=TRUE,tags=? WHERE id=?")) {
                p.setInt(1, e.version); p.setLong(2, e.changeset); p.setLong(3, e.ts); p.setLong(4, e.uid); p.setString(5, encTags(e.tags)); p.setLong(6, e.id);
                p.executeUpdate();
            }
            writeChildren(c, e);
        }
    }

    private void writeChildren(Connection c, Elem e) throws SQLException {
        String del = e.type == 'w' ? "DELETE FROM way_nodes WHERE way_id=?" : "DELETE FROM rel_members WHERE rel_id=?";
        try (PreparedStatement p = c.prepareStatement(del)) { p.setLong(1, e.id); p.executeUpdate(); }
        if (e.type == 'w') {
            try (PreparedStatement p = c.prepareStatement("INSERT INTO way_nodes(way_id,seq,node_id) VALUES(?,?,?)")) {
                for (int i = 0; i < e.nodes.length; i++) { p.setLong(1, e.id); p.setInt(2, i); p.setLong(3, e.nodes[i]); p.addBatch(); }
                p.executeBatch();
            }
        } else if (e.type == 'r') {
            try (PreparedStatement p = c.prepareStatement("INSERT INTO rel_members(rel_id,seq,mtype,ref,role) VALUES(?,?,?,?,?)")) {
                for (int i = 0; i < e.members.size(); i++) {
                    Elem.Member m = e.members.get(i);
                    p.setLong(1, e.id); p.setInt(2, i); p.setString(3, String.valueOf(m.type())); p.setLong(4, m.ref()); p.setString(5, m.role());
                    p.addBatch();
                }
                p.executeBatch();
            }
        }
    }

    private void markDeleted(Connection c, Elem d) throws SQLException {
        String tbl = d.type == 'n' ? "nodes" : d.type == 'w' ? "ways" : "relations";
        String extra = d.type == 'n' ? ",lat=NULL,lon=NULL" : d.type == 'w' ? ",minlat=NULL,minlon=NULL,maxlat=NULL,maxlon=NULL" : "";
        try (PreparedStatement p = c.prepareStatement("UPDATE " + tbl + " SET version=?,changeset=?,ts=?,uid=?,visible=FALSE,tags=''" + extra + " WHERE id=?")) {
            p.setInt(1, d.version); p.setLong(2, d.changeset); p.setLong(3, d.ts); p.setLong(4, d.uid); p.setLong(5, d.id);
            p.executeUpdate();
        }
        d.nodes = new long[0];
        d.members = new ArrayList<>();
        if (d.type != 'n') writeChildren(c, d);
    }

    // Untouched generated v1 lives in the current tables. Materialise it on the first edit.
    private void baseline(Connection c,Elem e)throws SQLException{
        if(e.version!=1||e.type=='r')return;
        try(var q=c.prepareStatement("SELECT 1 FROM "+(e.type=='n'?"node_hist":"way_hist")+" WHERE id=? AND version=1")){
            q.setLong(1,e.id);try(var r=q.executeQuery()){if(!r.next())insertHistory(c,e);}
        }
    }
    private void insertHistory(Connection c, Elem e) throws SQLException {
        if (e.type == 'n') {
            try (PreparedStatement p = c.prepareStatement("INSERT INTO node_hist(" + NODE_COLS + ") VALUES(?,?,?,?,?,?,?,?,?)")) {
                if (e.visible) bindNode(p, e);
                else { p.setLong(1, e.id); p.setInt(2, e.version); p.setLong(3, e.changeset); p.setLong(4, e.ts); p.setLong(5, e.uid); p.setBoolean(6, false); p.setNull(7, Types.INTEGER); p.setNull(8, Types.INTEGER); p.setString(9, ""); }
                p.executeUpdate();
            }
        } else {
            String sql = e.type == 'w' ? "INSERT INTO way_hist(id,version,changeset,ts,uid,visible,tags,nodes) VALUES(?,?,?,?,?,?,?,?)"
                : "INSERT INTO rel_hist(id,version,changeset,ts,uid,visible,tags,members) VALUES(?,?,?,?,?,?,?,?)";
            try (PreparedStatement p = c.prepareStatement(sql)) {
                bindMeta(p, e);
                p.setString(8, e.type == 'w' ? encNodes(e.nodes) : encMembers(e.members));
                p.executeUpdate();
            }
        }
    }

    private static void bindNode(PreparedStatement p, Elem e) throws SQLException {
        p.setLong(1, e.id); p.setInt(2, e.version); p.setLong(3, e.changeset); p.setLong(4, e.ts); p.setLong(5, e.uid);
        p.setBoolean(6, e.visible); p.setInt(7, e.lat); p.setInt(8, e.lon); p.setString(9, encTags(e.tags));
    }

    private static void bindMeta(PreparedStatement p, Elem e) throws SQLException {
        p.setLong(1, e.id); p.setInt(2, e.version); p.setLong(3, e.changeset); p.setLong(4, e.ts); p.setLong(5, e.uid);
        p.setBoolean(6, e.visible); p.setString(7, encTags(e.tags));
    }

    private void addWayBoxes(Connection c, Collection<Long> wayIds, Dirty d) throws SQLException {
        if (wayIds.isEmpty()) return;
        try (PreparedStatement q = c.prepareStatement("SELECT minlat,minlon,maxlat,maxlon FROM ways WHERE id = ANY(?) AND minlat IS NOT NULL")) {
            q.setArray(1, arr(c, new ArrayList<>(wayIds)));
            ResultSet rs = q.executeQuery();
            while (rs.next()) d.rect(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4));
        }
    }

    private void recomputeBoxes(Connection c, Set<Long> wayIds) throws SQLException {
        if (wayIds.isEmpty()) return;
        try (PreparedStatement q = c.prepareStatement("SELECT wn.way_id, MIN(n.lat), MIN(n.lon), MAX(n.lat), MAX(n.lon) FROM way_nodes wn JOIN nodes n ON n.id=wn.node_id WHERE wn.way_id = ANY(?) AND n.visible GROUP BY wn.way_id");
             PreparedStatement u = c.prepareStatement("UPDATE ways SET minlat=?,minlon=?,maxlat=?,maxlon=? WHERE id=?")) {
            q.setArray(1, arr(c, wayIds));
            ResultSet rs = q.executeQuery();
            while (rs.next()) { u.setInt(1, rs.getInt(2)); u.setInt(2, rs.getInt(3)); u.setInt(3, rs.getInt(4)); u.setInt(4, rs.getInt(5)); u.setLong(5, rs.getLong(1)); u.addBatch(); }
            u.executeBatch();
        }
    }

    // ------------------------------------------------------------------ bulk import (planet generation / imports)
    /** Fast path for creating lots of elements at once (Earth preset, imports). Everything is version 1 in one closed changeset. */
    final class Bulk {
        private final Connection c;
        private final long cs, uid, ts = now();
        private final PreparedStatement nIns, nHist, wIns, wHist, wnIns;
        private int pending;
        private boolean atomic,generated;
        void addJunctions(long id,long[] refs)throws SQLException{
            Elem e=get('w',id);
            if(e==null||!e.visible||refs.length>MAX_WAY_NODES)throw new SQLException("Invalid junction target");
            baseline(c,e);
            e.version++;e.changeset=cs;e.uid=uid;e.ts=ts;e.nodes=refs;
            updateCurrent(c,e);insertHistory(c,e);importedWays.add(id);
        }
        final Dirty dirty=new Dirty();
        long nodes, ways;

        private Bulk(Connection c, long uid, long cs) throws SQLException {
            this.c = c; this.uid = uid; this.cs = cs;
            nIns = c.prepareStatement("INSERT INTO nodes(" + NODE_COLS + ") VALUES(?,?,?,?,?,?,?,?,?)");
            nHist = c.prepareStatement("INSERT INTO node_hist(" + NODE_COLS + ") VALUES(?,?,?,?,?,?,?,?,?)");
            wIns = c.prepareStatement("INSERT INTO ways(id,version,changeset,ts,uid,visible,tags,minlat,minlon,maxlat,maxlon) VALUES(?,1,?,?,?,TRUE,?,?,?,?,?)");
            wHist = c.prepareStatement("INSERT INTO way_hist(id,version,changeset,ts,uid,visible,tags,nodes) VALUES(?,1,?,?,?,TRUE,?,?)");
            wnIns = c.prepareStatement("INSERT INTO way_nodes(way_id,seq,node_id) VALUES(?,?,?)");
        }

        long reserve(char kind) { return next[kind=='n'?0:kind=='w'?1:2].incrementAndGet(); }
        Connection transaction() { return c; }
        long changeset() { return cs; }

        // Fresh territory worlds preserve external ids, including cyclic relation references.
        final Set<Long> importedWays=new HashSet<>();
        void original(Elem e)throws SQLException{
            e.uid=uid;e.changeset=cs;e.ts=ts;
            insertCurrent(c,e);
            insertHistory(c,e);
            if(e.type=='w')importedWays.add(e.id);
            if(importedWays.size()>=1000){recomputeBoxes(c,importedWays);importedWays.clear();}
            next[e.type=='n'?0:e.type=='w'?1:2].accumulateAndGet(e.id,Math::max);
            if(e.type=='n')nodes++;else ways++;
        }

        long node(int lat, int lon, Map<String, String> tags) throws SQLException {
            long id = next[0].incrementAndGet();
            String t = encTags(tags);
            for (PreparedStatement p : generated?new PreparedStatement[]{nIns}:new PreparedStatement[]{nIns, nHist}) {
                p.setLong(1, id); p.setInt(2, 1); p.setLong(3, cs); p.setLong(4, ts); p.setLong(5, uid); p.setBoolean(6, true); p.setInt(7, lat); p.setInt(8, lon); p.setString(9, t);
                p.addBatch();
            }
            nodes++;
            tick(1);
            return id;
        }

        /** nodeIds in order; latlon is the matching flat [lat,lon,...] array (used for the bounding box). */
        long way(long[] nodeIds, int[] latlon, Map<String, String> tags) throws SQLException {
            if (nodeIds.length > MAX_WAY_NODES) throw new IllegalArgumentException("way too long for the API limit: " + nodeIds.length);
            long id = next[1].incrementAndGet();
            int minLat = Integer.MAX_VALUE, minLon = Integer.MAX_VALUE, maxLat = Integer.MIN_VALUE, maxLon = Integer.MIN_VALUE;
            for (int i = 0; i < latlon.length; i += 2) { minLat = Math.min(minLat, latlon[i]); maxLat = Math.max(maxLat, latlon[i]); minLon = Math.min(minLon, latlon[i + 1]); maxLon = Math.max(maxLon, latlon[i + 1]); }
            String t = encTags(tags);
            wIns.setLong(1, id); wIns.setLong(2, cs); wIns.setLong(3, ts); wIns.setLong(4, uid); wIns.setString(5, t);
            wIns.setInt(6, minLat); wIns.setInt(7, minLon); wIns.setInt(8, maxLat); wIns.setInt(9, maxLon); wIns.addBatch();
            if(!generated){wHist.setLong(1, id); wHist.setLong(2, cs); wHist.setLong(3, ts); wHist.setLong(4, uid); wHist.setString(5, t); wHist.setString(6, encNodes(nodeIds)); wHist.addBatch();}
            for (int i = 0; i < nodeIds.length; i++) { wnIns.setLong(1, id); wnIns.setInt(2, i); wnIns.setLong(3, nodeIds[i]); wnIns.addBatch(); }
            ways++;
            tick(1 + nodeIds.length);
            return id;
        }

        private void tick(int n) throws SQLException {
            pending += n;
            if (pending >= 20_000) flush();
        }

        void flush() throws SQLException {
            // parents before children; commit in chunks so the database file stays small
            nIns.executeBatch(); nHist.executeBatch(); wIns.executeBatch(); wHist.executeBatch(); wnIns.executeBatch();
            if(!atomic)c.commit();
            pending = 0;
        }
    }

    interface Loader { void run(Bulk b) throws Exception; }

    /** Runs loader in one bulk session and records it as a single closed changeset. Meant for planets nobody is editing yet. */
    long bulkLoad(long uid, String comment, Loader loader) throws Exception {
        return bulkLoad(uid,comment,false,loader);
    }

    // A survey must commit its samples, replaced geometry and migration marker together.
    long bulkLoad(long uid, String comment, boolean atomic, Loader loader) throws Exception {
        synchronized (writeLock) {
            try (Connection c = conn()) {
                c.setAutoCommit(false);
                try {
                    long cs;
                    try (ResultSet rs = c.createStatement().executeQuery("SELECT COALESCE(MAX(id),0)+1 FROM changesets")) { rs.next(); cs = rs.getLong(1); }
                    Bulk b = new Bulk(c, uid, cs);
                    b.atomic=atomic;
                    b.generated=atomic&&comment.startsWith("Minecraft • ");
                    loader.run(b);
                    b.flush();
                    recomputeBoxes(c,b.importedWays);
                    try (PreparedStatement p = c.prepareStatement("INSERT INTO changesets(id,uid,created,closed,open,tags,minlat,minlon,maxlat,maxlon,changes) VALUES(?,?,?,?,FALSE,?,-900000000,-1800000000,900000000,1800000000,?)")) {
                        p.setLong(1, cs); p.setLong(2, uid); p.setLong(3, now()); p.setLong(4, now());
                        p.setString(5, encTags(new LinkedHashMap<>(Map.of("comment", comment, "created_by", Version.GENERATOR)))); p.setInt(6, (int) Math.min(Integer.MAX_VALUE, b.nodes + b.ways));
                        p.executeUpdate();
                    }
                    long v = dataVersion.get() + 1;
                    try (PreparedStatement p = c.prepareStatement("MERGE INTO meta(k,v) KEY(k) VALUES('dataVersion',?)")) { p.setString(1, String.valueOf(v)); p.executeUpdate(); }
                    c.commit();
                    dataVersion.set(v);
                    coastVersion.incrementAndGet();
                    if(b.dirty.rects.isEmpty())b.dirty.all=true;
                    fire(b.dirty);
                    return cs;
                } catch (Exception e) {
                    c.rollback();
                    throw e;
                }
            }
        }
    }

    // ------------------------------------------------------------------ lifecycle
    /** Delete all map data and changesets; accounts stay. */
    void eraseMapData() throws SQLException {
        synchronized (writeLock) {
            try (Connection c = conn(); Statement s = c.createStatement()) {
                for (String t : new String[]{"mc_generated","mc_coasts","mc_roads","mc_chunks", "concept_sources", "concept_imports", "rel_members", "way_nodes", "relations", "ways", "nodes", "node_hist", "way_hist", "rel_hist", "changesets"}) s.execute("DELETE FROM " + t);
                s.execute("DELETE FROM meta WHERE k IN ('mc.area','mc.source','mc.shore','mc.graph','mc.simplified')");
                for (AtomicLong n : next) n.set(0);
                long v = dataVersion.incrementAndGet();
                s.execute("MERGE INTO meta(k,v) KEY(k) VALUES('dataVersion','" + v + "')");
            }
        }
        coastVersion.incrementAndGet();
        Dirty d = new Dirty();
        d.all = true;
        fire(d);
    }

    String getMeta(String k, String def) throws SQLException {
        try (Connection c = conn(); PreparedStatement q = c.prepareStatement("SELECT v FROM meta WHERE k=?")) {
            q.setString(1, k);
            ResultSet rs = q.executeQuery();
            return rs.next() ? rs.getString(1) : def;
        }
    }

    void setMeta(String k, String v) throws SQLException {
        try (Connection c = conn(); PreparedStatement p = c.prepareStatement("MERGE INTO meta(k,v) KEY(k) VALUES(?,?)")) {
            p.setString(1, k); p.setString(2, v); p.executeUpdate();
        }
    }

    @Override public void close() {
        synchronized (writeLock) {
            if (closed) return;
            closed = true;
            // Flush the journal without rewriting the entire store on every close.
            try (Connection c = pool.getConnection(); Statement s = c.createStatement()) {
                s.execute("CHECKPOINT SYNC");
            } catch (SQLException e) {
                throw new IllegalStateException("Could not finish saving the map database.",e);
            } finally { pool.dispose(); }
        }
    }
}
