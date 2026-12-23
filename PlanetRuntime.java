package realms;

import com.sun.net.httpserver.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;

/** One open planet: its database, tile renderer and embedded web/API server. Created on Open, destroyed on Close. */
final class PlanetRuntime implements AutoCloseable {
    final PlanetMeta meta;
    final Path dir;
    GeoDb db;
    MinecraftWorld minecraft;
    private final MapTools mapTools=new MapTools();
    final ConceptImport importer;
    Accounts acc;
    CartoRenderer tiles;
    private HttpServer http;
    private ExecutorService pool;
    volatile long startedAt;
    /** Bumped whenever cached tiles were actually invalidated; the web map long-polls this to refresh instantly. */
    final java.util.concurrent.atomic.AtomicLong tileVersion = new java.util.concurrent.atomic.AtomicLong();
    private final Object tileWait = new Object();
    private final Object pendingLock = new Object();
    private GeoDb.Dirty pending;                                       // MINUTE mode: changes waiting for the next flush
    private ScheduledExecutorService flusher;
    private final java.util.concurrent.atomic.AtomicInteger waiters = new java.util.concurrent.atomic.AtomicInteger();
    private final Map<String, Code> codes = new ConcurrentHashMap<>();
    private record Code(long uid, String challenge, String redirect, long expires) {}

    PlanetRuntime(PlanetMeta meta, Path dir) { this(meta,dir,new ConceptImport()); }
    PlanetRuntime(PlanetMeta meta, Path dir, ConceptImport importer) {
        this.meta = meta; this.dir = dir; this.importer = importer;
    }

    private final Map<String, Long> desktopTickets = new ConcurrentHashMap<>();
    String browserUrl(String path) throws Exception {
        if (!meta.autoLogin) return url()+path;
        String ticket = UUID.randomUUID().toString();
        desktopTickets.values().removeIf(t -> t < System.currentTimeMillis());
        desktopTickets.put(ticket,System.currentTimeMillis()+60000);
        return url()+"/desktop-login?ticket="+ticket+"&next="+URLEncoder.encode(path.isEmpty()?"/":path,StandardCharsets.UTF_8);
    }
    String url() { return "http://localhost:" + meta.port; }

    void start() throws Exception {
        Path linkedDay=meta.minecraft()?BridgeUpdate.check(dir):null;
        db = new GeoDb(dir.resolve("db"));
        acc = new Accounts(db);
        if(meta.minecraft())try{
            MinecraftWater.upgrade(db,acc.list().stream().filter(Accounts.User::isAdmin).findFirst().orElseThrow().id());
        }catch(Exception failure){db.close();throw failure;}
        tiles = new CartoRenderer(db, meta, dir,()->{
            tileVersion.incrementAndGet();
            synchronized(tileWait){tileWait.notifyAll();}
        });
        Path cache = dir.resolve("tilecache");
        Files.createDirectories(cache);
        String stamp = Files.exists(cache.resolve(".version")) ? Files.readString(cache.resolve(".version")).trim() : "";
        if (!stamp.equals("carto-5.9.0-m2-"+db.dataVersion.get())) wipeCache();
        db.onChange.add(this::changed);
        if (meta.tileUpdate.equals("MINUTE")) {
            flusher = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "tile-flush-" + meta.id); t.setDaemon(true); return t; });
            long ms = Long.getLong("realms.minuteMs", 60_000L);
            flusher.scheduleAtFixedRate(this::flushPending, ms, ms, TimeUnit.MILLISECONDS);
        }
        try {
            http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), meta.port), 128);
        } catch (BindException e) {
            db.close();
            throw new IOException("Port " + meta.port + " is already in use. Close whatever is using it, or change this planet's port.", e);
        }
        pool = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "planet-" + meta.id); t.setDaemon(true); return t; });
        http.setExecutor(pool);
        http.createContext("/", this::handle);
        if(meta.minecraft()){
            Path day=linkedDay!=null?linkedDay:dir.resolve("survey");
            long owner=acc.list().stream().filter(Accounts.User::isAdmin).findFirst().orElseThrow().id();
            minecraft=new MinecraftWorld(day,db,owner);
            minecraft.survey=dir.resolve("survey");
            minecraft.area=MinecraftScan.Bounds.load(db);
            minecraft.start();
        }
        http.start();
        startedAt = System.currentTimeMillis();
    }

    private synchronized void wipeCache() throws IOException {
        Path cache = dir.resolve("tilecache");
        PlanetManager.deleteTree(cache);
        Files.createDirectories(cache);
        Files.writeString(cache.resolve(".version"), "carto-5.9.0-m2-"+db.dataVersion.get());
    }

    /** A save was committed. INSTANT: drop the affected tiles now. MINUTE: remember it and apply on the next flush. */
    private void changed(GeoDb.Dirty d) {
        if (meta.tileUpdate.equals("MINUTE")) {
            synchronized (pendingLock) {
                if (pending == null) pending = new GeoDb.Dirty();
                pending.all |= d.all;
                if (!pending.all) pending.rects.addAll(d.rects);
            }
        } else invalidate(d);
    }

    private void flushPending() {
        GeoDb.Dirty d;
        synchronized (pendingLock) { d = pending; pending = null; }
        if (d != null) invalidate(d);
    }

    private static final int TILE_MARGIN_PX = 416;     // labels and wide lines reach beyond the changed feature

    private synchronized void invalidate(GeoDb.Dirty d) {
        try {
            Path cache = dir.resolve("tilecache");
            if (d.all || d.rects.size() > 500) wipeCache();
            else {
                for (int z = 0; z <= 19; z++) {
                    int max = (1 << z) - 1;
                    Set<Long> doomed = new HashSet<>();
                    boolean wholeLevel = false;
                    for (int[] r : d.rects) {
                        double[] a = proj(r[2] / 1e7, r[1] / 1e7, z), b = proj(r[0] / 1e7, r[3] / 1e7, z);   // top-left, bottom-right in world pixels
                        int x0 = (int) Math.max(0, Math.floor((a[0] - TILE_MARGIN_PX) / 256)), x1 = (int) Math.min(max, Math.floor((b[0] + TILE_MARGIN_PX) / 256));
                        int y0 = (int) Math.max(0, Math.floor((a[1] - TILE_MARGIN_PX) / 256)), y1 = (int) Math.min(max, Math.floor((b[1] + TILE_MARGIN_PX) / 256));
                        if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) > 4096) { wholeLevel = true; break; }
                        for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) doomed.add(((long) x << 32) | y);
                    }
                    if (wholeLevel) PlanetManager.deleteTree(cache.resolve(String.valueOf(z)));
                    else for (long k : doomed) Files.deleteIfExists(cache.resolve(String.valueOf(z)).resolve(String.valueOf((int) (k >> 32))).resolve((int) k + ".png"));
                }
                Files.writeString(cache.resolve(".version"), "carto-5.9.0-m2-"+db.dataVersion.get());
            }
        } catch (IOException e) { try { wipeCache(); } catch (IOException ignored) {} }
        tileVersion.incrementAndGet();
        synchronized (tileWait) { tileWait.notifyAll(); }
    }

    private static double[] proj(double lat, double lon, int z) {
        double n = 256.0 * (1L << z);
        lat = Math.max(-85.0511, Math.min(85.0511, lat));
        double s = Math.sin(Math.toRadians(lat));
        return new double[]{(lon + 180.0) / 360.0 * n, (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * n};
    }

    @Override public void close() {
        if(minecraft!=null)minecraft.close();
        if (flusher != null) { flusher.shutdownNow(); flusher = null; }
        if (db != null) flushPending();                       // never leave the cache out of step with the data
        synchronized (tileWait) { tileWait.notifyAll(); }
        if (http != null) { http.stop(0); http = null; }
        if (tiles != null) tiles.close();
        if (pool != null) pool.shutdownNow();
        if (db != null) { db.close(); db = null; }
        startedAt = 0;
    }

    // ------------------------------------------------------------------ plumbing
    private void handle(HttpExchange ex) {
        try {
            route(ex);
        } catch (ApiError e) {
            if (DEBUG) System.err.println("[http-error] " + e.status + " " + e.getMessage());
            try {
                byte[] b = (e.getMessage() + "\n").getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Error", e.getMessage().replaceAll("[^\\x20-\\x7E]", "?"));
                if (e.status == 401 && ex.getRequestHeaders().getFirst("Sec-Fetch-Mode") == null)
                    ex.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"" + meta.name.replaceAll("[^A-Za-z0-9 ]", "") + "\"");
                send(ex, e.status, "text/plain; charset=utf-8", b);
            } catch (IOException ignored) {}
        } catch (Throwable t) {
            t.printStackTrace();
            try { send(ex, 500, "text/plain; charset=utf-8", ("Internal error: " + t + "\n").getBytes(StandardCharsets.UTF_8)); } catch (IOException ignored) {}
        } finally {
            if (DEBUG) System.err.println("[http] " + ex.getRequestMethod() + " " + ex.getRequestURI() + " -> " + ex.getResponseCode());
            ex.close();
        }
    }

    private static final boolean DEBUG = Boolean.getBoolean("realms.debug");

    private static void send(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        if (status == 304 || ex.getRequestMethod().equals("HEAD")) { ex.sendResponseHeaders(status, -1); return; }
        ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) ex.getResponseBody().write(body);
    }

    private static void text(HttpExchange ex, int st, String type, String s) throws IOException { send(ex, st, type + "; charset=utf-8", s.getBytes(StandardCharsets.UTF_8)); }

    private static void redirect(HttpExchange ex, String to, String cookie) throws IOException {
        if (cookie != null) ex.getResponseHeaders().add("Set-Cookie", cookie);
        ex.getResponseHeaders().set("Location", to);
        ex.sendResponseHeaders(302, -1);
    }

    private static Map<String, String> params(String raw) {
        Map<String, String> m = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return m;
        for (String kv : raw.split("&")) {
            if (kv.isEmpty()) continue;
            int i = kv.indexOf('=');
            String k = URLDecoder.decode(i < 0 ? kv : kv.substring(0, i), StandardCharsets.UTF_8);
            String v = i < 0 ? "" : URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
            m.put(k, v);
        }
        return m;
    }

    private static Map<String, String> query(HttpExchange ex) { return params(ex.getRequestURI().getRawQuery()); }

    private static String body(HttpExchange ex) throws IOException {
        String enc = ex.getRequestHeaders().getFirst("Content-Encoding");
        try (InputStream raw = ex.getRequestBody();
             InputStream in = enc == null ? raw : enc.equalsIgnoreCase("gzip") ? new java.util.zip.GZIPInputStream(raw)
                 : enc.equalsIgnoreCase("deflate") ? new java.util.zip.InflaterInputStream(raw) : raw) {
            byte[] b = in.readNBytes(64 * 1024 * 1024);   // decompressed size limit
            return new String(b, StandardCharsets.UTF_8);
        } catch (java.util.zip.ZipException e) { throw new ApiError(400, "Request body is not valid " + enc + " data"); }
    }

    private String origin(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        return "http://" + (host == null ? "localhost:" + meta.port : host);
    }

    // ------------------------------------------------------------------ authentication
    private Accounts.User principal(HttpExchange ex) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth != null) {
            // A non-secret iD session marker only. The HttpOnly cookie authenticates each request.
            if(meta.minecraft() && auth.equals("Bearer realms-session")){
                Accounts.User current=sessionUser(ex);
                if(current==null)throw new ApiError(401,"Sign in to this realm again.");
                return current;
            }
            if (auth.regionMatches(true, 0, "Bearer ", 0, 7)) { Accounts.User u = acc.byToken(auth.substring(7).trim()); if (u != null) return u; }
            else if (auth.regionMatches(true, 0, "Basic ", 0, 6)) {
                try {
                    String[] up = new String(Base64.getDecoder().decode(auth.substring(6).trim()), StandardCharsets.UTF_8).split(":", 2);
                    if (up.length == 2) { Accounts.User u = acc.authenticate(up[0], up[1]); if (u != null) return u; }
                } catch (IllegalArgumentException ignored) {}
            }
        }
        return sessionUser(ex);
    }

    private Accounts.User sessionUser(HttpExchange ex) {
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies != null) for (String h : cookies) for (String c : h.split(";")) {
            c = c.trim();
            if (c.startsWith("realms_session=")) return acc.byToken(c.substring(15));
        }
        return null;
    }

    private Accounts.User requireRead(HttpExchange ex) {
        Accounts.User u = principal(ex);
        if (u == null && meta.accessMode.equals("PRIVATE")) throw new ApiError(401, "This planet is private. Please log in.");
        return u;
    }

    private Accounts.User requireWrite(HttpExchange ex) {
        Accounts.User u = principal(ex);
        if (u == null && meta.accessMode.equals("OPEN")) u = Accounts.GUEST;
        if (u == null) throw new ApiError(401, "Couldn't authenticate you");
        if (!u.canEdit()) throw new ApiError(403, "Your role (" + u.role() + ") on this planet is read-only.");
        return u;
    }

    private String sessionCookie(String token) { return "realms_session=" + token + "; Path=/; HttpOnly; SameSite=Lax; Max-Age=2592000"; }

    // ------------------------------------------------------------------ routing
    private void route(HttpExchange ex) throws Exception {
        String path = ex.getRequestURI().getPath();
        String m = ex.getRequestMethod();
        if (m.equals("OPTIONS")) { ex.getResponseHeaders().add("Allow", "GET,POST,PUT,DELETE"); send(ex, 204, "text/plain", new byte[0]); return; }
        if (path.equals("/desktop-login") && m.equals("GET")) {
            var q = query(ex); Long expires = desktopTickets.remove(q.getOrDefault("ticket",""));
            if (!meta.autoLogin || !ex.getRemoteAddress().getAddress().isLoopbackAddress() || expires == null || expires < System.currentTimeMillis()) throw new ApiError(403,"Invalid desktop login");
            Accounts.User admin = acc.list().stream().filter(Accounts.User::isAdmin).findFirst().orElseThrow();
            String next=q.getOrDefault("next","/"); if (!List.of("/","/edit/","/connect").contains(next)) next="/";
            redirect(ex,next,sessionCookie(acc.newToken(admin.id()))); return;
        }
        if (path.equals("/") ) { Accounts.User u = principal(ex); if (u == null && meta.accessMode.equals("PRIVATE")) { redirect(ex, "/login", null); return; } text(ex, 200, "text/html", Pages.viewer(meta, u == null ? null : u.name())); return; }
        if (path.equals("/health")) { text(ex, 200, "text/plain", "OK\n"); return; }
        if (path.equals("/status.json")) {
            Map<String, String> q = query(ex);
            String since = q.get("since");
            if (since != null && !since.isEmpty() && waiters.get() < 200) {        // long-poll: answer the moment tiles change (or after "wait" seconds)
                long sv = Long.parseLong(since), until = System.currentTimeMillis() + Math.min(25, Long.parseLong(q.getOrDefault("wait", "25"))) * 1000L;
                waiters.incrementAndGet();
                try {
                    synchronized (tileWait) {
                        while (tileVersion.get() <= sv && db != null && System.currentTimeMillis() < until) tileWait.wait(Math.max(1, until - System.currentTimeMillis()));
                    }
                } finally { waiters.decrementAndGet(); }
            }
            text(ex, 200, "application/json", "{\"name\":" + Json.compact(meta.name) + ",\"type\":\"" + meta.type + "\",\"dataVersion\":" + db.dataVersion.get() + ",\"tileVersion\":" + tileVersion.get()
                + ",\"tileUpdate\":\"" + meta.tileUpdate + "\",\"engine\":\"" + Version.ENGINE + "\"}");
            return;
        }
        if (path.startsWith("/api/")) { api(ex, path, m); return; }
        if(path.equals("/places.json")){
            requireRead(ex);
            text(ex,200,"application/json",mapTools.search(db,query(ex).getOrDefault("q","")));
            return;
        }
        if(path.equals("/network.json")){
            requireRead(ex);
            byte[] roads=mapTools.network(db,query(ex).getOrDefault("bbox",""));
            ex.getResponseHeaders().set("Content-Encoding","gzip");
            send(ex,200,"application/json",roads);
            return;
        }
        if (path.equals("/mods.json")) {
            requireRead(ex);
            ex.getResponseHeaders().set("Cache-Control","no-store");
            text(ex,200,"application/json",Mods.layers(meta.id));
            return;
        }
        if(path.equals("/carto-retry")&&m.equals("POST")){
            requireRead(ex);
            if(!"1".equals(ex.getRequestHeaders().getFirst("X-Realms-Retry")))throw new ApiError(403,"Local request required");
            tiles.retry();text(ex,200,"text/plain","OK");return;
        }
        if(path.equals("/history")){
            requireRead(ex);
            StringBuilder page=new StringBuilder("<div class=card><a href='/'>Back to map</a><h1>Recent changes</h1>");
            try(var c=db.conn();var statement=c.createStatement();var rows=statement.executeQuery("SELECT id,changes,created FROM changesets ORDER BY id DESC LIMIT 100")){
                while(rows.next())page.append("<p><a href='/changeset/").append(rows.getLong(1)).append("'>#").append(rows.getLong(1))
                    .append("</a> · ").append(rows.getLong(2)).append(" changes · ").append(Osm.ts(rows.getLong(3))).append("</p>");
            }
            text(ex,200,"text/html",Pages.page("History",page.append("</div>").toString()));return;
        }
        if(path.startsWith("/static/ogf/")){staticFile(ex,Dirs.web().resolve("ogf"),path.substring("/static/ogf/".length()));return;}
        if (path.equals("/carto-status")) {
            requireRead(ex);
            text(ex,200,"application/json",Json.compact(Map.of("message",tiles.status,"failed",tiles.failed)));
            return;
        }
        if(meta.minecraft() && path.equals("/edit/data/imagery.min.json")){
            requireRead(ex);
            text(ex,200,"application/json",MinecraftLayers.IMAGERY);
            return;
        }
        if(minecraft!=null && path.startsWith("/minecraft/")){
            requireRead(ex);
            ex.getResponseHeaders().set("Cache-Control","no-store");
            if(path.equals("/minecraft/status")){
                text(ex,200,"text/plain",(minecraft.day.equals(minecraft.survey)?"":MinecraftSetup.signal(minecraft.day)+" • ")+minecraft.status);
                return;
            }
            if(path.startsWith("/minecraft/hybrid/")){
                tile(ex,path.replace("/minecraft/hybrid/","/tiles/"));return;
            }
            var tile=java.util.regex.Pattern.compile("/minecraft/([0-9]{2})/([0-9]{1,7})/([0-9]{1,7})[.]png").matcher(path);
            if(!tile.matches())throw new ApiError(404,"Bad Minecraft tile");
            int z=Integer.parseInt(tile.group(1)),x=Integer.parseInt(tile.group(2)),y=Integer.parseInt(tile.group(3));
            if(z<14 || z>22 || x>=(1<<z) || y>=(1<<z))throw new ApiError(404,"Outside map");
            send(ex,200,"image/png",minecraft.tile(z,x,y));
            return;
        }
        if (path.startsWith("/tiles/")) { tile(ex, path); return; }
        if (path.startsWith("/oauth2/")) { oauth(ex, path, m); return; }
        if (path.equals("/login")) { login(ex, m); return; }
        if (path.equals("/logout")) { List<String> c = ex.getRequestHeaders().get("Cookie"); Accounts.User u = sessionUser(ex); if (c != null) for (String h : c) for (String x : h.split(";")) if (x.trim().startsWith("realms_session=")) acc.dropToken(x.trim().substring(15)); redirect(ex, "/", "realms_session=; Path=/; Max-Age=0"); return; }
        if (path.equals("/register")) { register(ex, m); return; }
        if (path.startsWith("/changeset/")) {
            requireRead(ex);
            long id;
            try { id = Long.parseLong(path.substring(11)); } catch (NumberFormatException e) { throw new ApiError(404, "Not found"); }
            GeoDb.Changeset c = db.changeset(id);
            if (c == null) throw new ApiError(404, "Changeset " + id + " not found");
            String where = c.bbox() == null ? "" : "<p><a class=\"btn\" href=\"/#map=17/" + Osm.deg((c.bbox()[0] + c.bbox()[2]) / 2) + "/" + Osm.deg((c.bbox()[1] + c.bbox()[3]) / 2) + "\">Show on map</a></p>";
            text(ex, 200, "text/html", Pages.page("Changeset " + id, "<div class=\"card\"><h1>Changeset " + id + "</h1><p>By <b>" + Pages.h(db.userName(c.uid())) + "</b> on " + Osm.ts(c.created())
                + "</p><p>Comment: " + Pages.h(c.tags().getOrDefault("comment", "(none)")) + "</p><p>" + c.changes() + " changes - " + (c.open() ? "still open" : "closed") + "</p>" + where
                + "<p><a href=\"/api/0.6/changeset/" + id + "\">API / XML</a></p></div>"));
            return;
        }
        if (path.equals("/connect")) { text(ex, 200, "text/html", Pages.connect(meta, origin(ex))); return; }
        if (meta.concept() && path.equals("/concept/import")) {
            if (!m.equals("POST") || !"1".equals(ex.getRequestHeaders().getFirst("X-Realms-Import")))
                throw new ApiError(400,"Use the Concept Mode import button.");
            var user = requireWrite(ex);
            var result = importer.run(db,user.id(),query(ex).getOrDefault("bbox",""));
            text(ex,result.status(),"application/json",Json.compact(result.body()));
            return;
        }
        if (meta.concept() && path.equals("/concept/import-file")) {
            if (!m.equals("POST") || !"1".equals(ex.getRequestHeaders().getFirst("X-Realms-Import")))
                throw new ApiError(400, "Use the Load OSM control.");
            var user = requireWrite(ex);
            String label = query(ex).getOrDefault("name", "");
            String xml = body(ex);
            if (xml.length() > 48 * 1024 * 1024) throw new ApiError(413, "File too large (48 MiB limit).");
            var result = importer.runFile(db, user.id(), xml, label);
            text(ex, result.status(), "application/json", Json.compact(result.body()));
            return;
        }
        if (path.equals("/edit")) { redirect(ex, "/edit/", null); return; }
        if (path.equals("/edit/") || path.equals("/edit/index.html")) {
            var user=sessionUser(ex);
            boolean desktop=meta.minecraft() && meta.autoLogin && user!=null && user.canEdit();
            text(ex,200,"text/html",Pages.editor(meta,desktop));return;
        }
        if(meta.minecraft() && path.startsWith("/cdn/")){
            String local=switch(path){
                case "/cdn/oci/dist/json/featureCollection.min.json","/cdn/nsi/dist/json/featureCollection.min.json" -> "{\"type\":\"FeatureCollection\",\"features\":[]}";
                case "/cdn/oci/dist/json/resources.min.json" -> "{\"resources\":{}}";
                case "/cdn/oci/dist/json/defaults.min.json" -> "{\"defaults\":{}}";
                case "/cdn/nsi/dist/json/nsi.min.json" -> "{\"nsi\":{}}";
                case "/cdn/nsi/dist/wikidata/wikidata.min.json" -> "{\"wikidata\":{}}";
                case "/cdn/nsi/dist/wikidata/dissolved.min.json" -> "{\"dissolved\":{}}";
                case "/cdn/nsi/dist/json/replacements.min.json" -> "{\"replacements\":{}}";
                case "/cdn/nsi/dist/json/trees.min.json" -> "{\"trees\":{}}";
                case "/cdn/nsi/dist/json/genericWords.min.json" -> "{\"genericWords\":[]}";
                case "/cdn/nominatim/reverse" -> "{}";
                default -> path.startsWith("/cdn/taginfo/")?"{\"data\":[],\"total\":0}":null;
            };
            if(local!=null){text(ex,200,"application/json",local);return;}
        }
        if (path.startsWith("/edit/")) { staticFile(ex, Dirs.web().resolve("id"), path.substring(6)); return; }
        if (path.startsWith("/static/leaflet/")) { staticFile(ex, Dirs.web().resolve("leaflet"), path.substring(16)); return; }
        if (path.startsWith("/cdn/schema/")) { staticFile(ex, Dirs.web().resolve("schema"), path.substring(12)); return; }
        if (path.startsWith("/cdn/")) { throw new ApiError(404, "Not bundled: " + path); }   // NSI / OCI / wmf are not used offline
        throw new ApiError(404, "Not found: " + path);
    }

    private static final Map<String, String> TYPES = Map.ofEntries(Map.entry("html", "text/html; charset=utf-8"), Map.entry("js", "text/javascript; charset=utf-8"),
        Map.entry("css", "text/css; charset=utf-8"), Map.entry("json", "application/json; charset=utf-8"), Map.entry("png", "image/png"), Map.entry("svg", "image/svg+xml"),
        Map.entry("gif", "image/gif"), Map.entry("jpg", "image/jpeg"), Map.entry("woff2", "font/woff2"), Map.entry("woff", "font/woff"), Map.entry("map", "application/json"),
        Map.entry("ico", "image/x-icon"), Map.entry("txt", "text/plain; charset=utf-8"));

    private void staticFile(HttpExchange ex, Path root, String rel) throws IOException {
        Path f = root.resolve(rel).normalize();
        if (!f.startsWith(root.normalize()) || !Files.isRegularFile(f)) throw new ApiError(404, "Not found: " + rel);
        String name = f.getFileName().toString();
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase() : "";
        ex.getResponseHeaders().set("Content-Type", TYPES.getOrDefault(ext, "application/octet-stream"));
        ex.getResponseHeaders().set("Cache-Control", "max-age=300");
        long len = Files.size(f);
        ex.sendResponseHeaders(200, len == 0 ? -1 : len);
        if (len > 0) Files.copy(f, ex.getResponseBody());
    }

    // ------------------------------------------------------------------ tiles
    private void tile(HttpExchange ex, String path) throws Exception {
        requireRead(ex);
        String[] p = path.substring(7).replace(".png", "").split("/");
        int z, x, y;
        try { z = Integer.parseInt(p[0]); x = Integer.parseInt(p[1]); y = Integer.parseInt(p[2]); } catch (Exception e) { throw new ApiError(404, "Bad tile address"); }
        if (z < 0 || z > 19 || x < 0 || y < 0 || x >= (1 << z) || y >= (1 << z)) throw new ApiError(404, "Tile out of range");
        boolean hybrid=ex.getRequestURI().getPath().startsWith("/minecraft/hybrid/");
        boolean transform=minecraft!=null && (hybrid || minecraft.area.width()!=0);
        Path f = dir.resolve("tilecache").resolve(String.valueOf(z)).resolve(String.valueOf(x)).resolve(y + ".png");
        byte[] data = null;
        String etag = null;
        try {
            if (Files.isRegularFile(f)) {
                etag = "\"" + Files.getLastModifiedTime(f).toMillis() + "-" + Files.size(f) + "\"";
                if (!transform && etag.equals(ex.getRequestHeaders().getFirst("If-None-Match"))) { ex.getResponseHeaders().set("ETag", etag); send(ex, 304, "image/png", new byte[0]); return; }
                data = Files.readAllBytes(f);
            }
        } catch (IOException e) { data = null; etag = null; }
        if (data == null) {
            long v = db.dataVersion.get();
            var rendered=tiles.tile(z,x,y);
            data=rendered.data();
            ex.getResponseHeaders().set("X-Realms-Renderer",rendered.carto()?"mapnik":"local-preview");
            if(!rendered.carto() && !transform){
                send(ex,200,"image/png",data);
                return;
            }
            etag = null;
            if (rendered.carto() && db.dataVersion.get() == v) {      // only cache if nothing was saved while we were drawing
                try {
                    Files.createDirectories(f.getParent());
                    Path tmp = f.resolveSibling(y + ".tmp" + Thread.currentThread().getId());
                    Files.write(tmp, data);
                    Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
                    etag = "\"" + Files.getLastModifiedTime(f).toMillis() + "-" + Files.size(f) + "\"";
                } catch (IOException ignored) {}
            }
        }
        if(transform){
            if(hybrid){
                var base=javax.imageio.ImageIO.read(new ByteArrayInputStream(minecraft.tile(z,x,y)));
                var g=base.createGraphics();
                g.setComposite(java.awt.AlphaComposite.SrcOver.derive(.54f));
                g.drawImage(javax.imageio.ImageIO.read(new ByteArrayInputStream(data)),0,0,null);
                g.dispose();
                data=MinecraftScan.png(base);
            }
            data=minecraft.area.ocean(data,z,x,y);
            etag=null;
        }
        if (etag != null) ex.getResponseHeaders().set("ETag", etag);
        send(ex, 200, "image/png", data);
    }

    // ------------------------------------------------------------------ website login / register
    private void login(HttpExchange ex, String m) throws Exception {
        if (m.equals("POST")) {
            Map<String, String> f = params(body(ex));
            Accounts.User u = acc.authenticate(f.get("username"), f.get("password"));
            if (u == null) { text(ex, 200, "text/html", Pages.loginForm(meta, "/login", "", "Wrong username or password.", null, false, meta.registration.equals("OPEN"), "Log in")); return; }
            redirect(ex, "/", sessionCookie(acc.newToken(u.id())));
            return;
        }
        text(ex, 200, "text/html", Pages.loginForm(meta, "/login", "", null, null, false, meta.registration.equals("OPEN"), "Log in"));
    }

    private void register(HttpExchange ex, String m) throws Exception {
        if (!meta.registration.equals("OPEN")) { text(ex, 403, "text/html", Pages.page("Registration closed", "<div class=\"card\"><h1>Registration is closed</h1><p>Ask this planet's administrator to create an account for you.</p><a class=\"btn\" href=\"/login\">Log in</a></div>")); return; }
        if (m.equals("POST")) {
            Map<String, String> f = params(body(ex));
            try {
                if (!Objects.equals(f.get("password"), f.get("confirm"))) throw new IllegalArgumentException("The passwords don't match.");
                Accounts.User u = acc.create(f.getOrDefault("username", ""), f.getOrDefault("password", ""), "mapper");
                redirect(ex, "/", sessionCookie(acc.newToken(u.id())));
            } catch (IllegalArgumentException e) { text(ex, 200, "text/html", Pages.registerForm(meta, e.getMessage())); }
            return;
        }
        text(ex, 200, "text/html", Pages.registerForm(meta, null));
    }

    // ------------------------------------------------------------------ OAuth 2 (what iD talks to)
    private boolean redirectAllowed(String uri, HttpExchange ex) {
        try {
            URI u = new URI(uri);
            String h = u.getHost();
            if (h == null || !(u.getScheme().equals("http") || u.getScheme().equals("https"))) return false;
            String host = ex.getRequestHeaders().getFirst("Host");
            if (host != null && host.startsWith(h)) return true;
            return h.equals("localhost") || h.equals("127.0.0.1") || h.equals("[::1]");
        } catch (Exception e) { return false; }
    }

    private void oauth(HttpExchange ex, String path, String m) throws Exception {
        if (path.equals("/oauth2/authorize")) {
            Map<String, String> p = m.equals("POST") ? params(body(ex)) : query(ex);
            String redirect = p.getOrDefault("redirect_uri", "");
            if (!redirectAllowed(redirect, ex)) throw new ApiError(400, "redirect_uri is not allowed for this planet");
            if (!"code".equals(p.get("response_type"))) throw new ApiError(400, "response_type must be code");
            StringBuilder hf = new StringBuilder();
            for (String k : new String[]{"client_id", "redirect_uri", "response_type", "scope", "state", "code_challenge", "code_challenge_method"}) hf.append(Pages.hidden(k, p.getOrDefault(k, "")));
            Accounts.User session = sessionUser(ex);
            boolean guestOk = meta.accessMode.equals("OPEN");
            boolean auto = m.equals("GET") && meta.autoLogin && session != null && session.canEdit() && redirect.startsWith(url()+"/");
            if (m.equals("POST") || auto) {
                String action = auto ? "allow" : p.getOrDefault("action", "login");
                Accounts.User u = null;
                String err = null;
                if (action.equals("allow")) u = session;
                else if (action.equals("guest") && guestOk) u = Accounts.GUEST;
                else { u = acc.authenticate(p.get("username"), p.get("password")); if (u == null) err = "Wrong username or password."; }
                if (u == null && err == null) err = "Please sign in.";
                if (u != null && !u.canEdit() && !action.equals("login")) err = "Your role is read-only.";
                if (err != null) { text(ex, 200, "text/html", Pages.loginForm(meta, "/oauth2/authorize", hf.toString(), err, session == null ? null : session.name(), guestOk, meta.registration.equals("OPEN"), "Authorize editor")); return; }
                byte[] rnd = new byte[24];
                new java.security.SecureRandom().nextBytes(rnd);
                String code = Base64.getUrlEncoder().withoutPadding().encodeToString(rnd);
                codes.put(code, new Code(u.id(), p.getOrDefault("code_challenge", ""), redirect, System.currentTimeMillis() + 300_000));
                codes.values().removeIf(c -> c.expires() < System.currentTimeMillis());
                String cookie = u.id() == 0 ? null : (session != null && session.id() == u.id() ? null : sessionCookie(acc.newToken(u.id())));
                String to = redirect + (redirect.contains("?") ? "&" : "?") + "code=" + URLEncoder.encode(code, StandardCharsets.UTF_8)
                    + (p.getOrDefault("state", "").isEmpty() ? "" : "&state=" + URLEncoder.encode(p.get("state"), StandardCharsets.UTF_8));
                redirect(ex, to, cookie);
                return;
            }
            text(ex, 200, "text/html", Pages.loginForm(meta, "/oauth2/authorize", hf.toString(), null, session == null ? null : session.name(), guestOk, meta.registration.equals("OPEN"), "Authorize editor"));
            return;
        }
        if (path.equals("/oauth2/token") && m.equals("POST")) {
            Map<String, String> p = query(ex);
            p.putAll(params(body(ex)));
            Code c = codes.remove(p.getOrDefault("code", ""));
            if (c == null || c.expires() < System.currentTimeMillis()) { text(ex, 400, "application/json", "{\"error\":\"invalid_grant\"}"); return; }
            if (!c.challenge().isEmpty()) {
                String v = p.getOrDefault("code_verifier", "");
                String h = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.US_ASCII)));
                if (!h.equals(c.challenge())) { text(ex, 400, "application/json", "{\"error\":\"invalid_grant\",\"error_description\":\"PKCE verification failed\"}"); return; }
            }
            if (!c.redirect().equals(p.getOrDefault("redirect_uri", c.redirect()))) { text(ex, 400, "application/json", "{\"error\":\"invalid_grant\"}"); return; }
            String tok = acc.newToken(c.uid());
            text(ex, 200, "application/json", "{\"access_token\":\"" + tok + "\",\"token_type\":\"Bearer\",\"scope\":\"read_prefs write_prefs write_api read_gpx write_notes\",\"created_at\":" + System.currentTimeMillis() / 1000 + "}");
            return;
        }
        throw new ApiError(404, "Not found");
    }

    // ------------------------------------------------------------------ the OSM API
    private void api(HttpExchange ex, String path, String method) throws Exception {
        boolean json = path.endsWith(".json");
        if (json) path = path.substring(0, path.length() - 5);
        String ctype = json ? "application/json" : "text/xml";
        if (path.equals("/api/versions")) { text(ex, 200, ctype, json ? "{\"versions\":[\"0.6\"]}" : Osm.HEAD + "<osm generator=\"" + Version.GENERATOR + "\"><api><version>0.6</version></api></osm>\n"); return; }
        if (path.equals("/api/capabilities") || path.equals("/api/0.6/capabilities")) { text(ex, 200, ctype, capabilities(json)); return; }
        if (!path.startsWith("/api/0.6/")) throw new ApiError(404, "Unsupported API version");
        String[] seg = path.substring(9).split("/");
        String s0 = seg[0];
        Map<String, String> q = query(ex);

        switch (s0) {
            case "map": {
                requireRead(ex);
                if (!method.equals("GET")) throw new ApiError(405, "Method not allowed");
                String bb = q.get("bbox");
                if (bb == null) throw new ApiError(400, "The parameter bbox is required, and must be of the form min_lon,min_lat,max_lon,max_lat");
                double[] b = parseBbox(bb);
                double area = (b[2] - b[0]) * (b[3] - b[1]);
                if (area > 0.25) throw new ApiError(400, "The maximum bbox size is 0.25, and your request was too large. Either request a smaller area, or use planet.osm");
                List<Elem> els = db.map(b[0], b[1], b[2], b[3]);
                text(ex, 200, ctype, json ? Osm.jsonDoc(els, db, b) : Osm.xmlDoc(els, db, b));
                return;
            }
            case "node": case "way": case "relation": element(ex, seg, method, json, ctype); return;
            case "nodes": case "ways": case "relations": {
                requireRead(ex);
                char t = Elem.typeChar(s0.substring(0, s0.length() - 1));
                String ids = q.get(s0);
                if (ids == null || ids.isBlank()) throw new ApiError(400, "The parameter " + s0 + " is required");
                List<Long> l = new ArrayList<>();
                for (String s : ids.split(",")) { try { l.add(Long.parseLong(s.trim().replaceAll("v\\d+$", ""))); } catch (NumberFormatException e) { throw new ApiError(400, "Bad id " + s); } }
                List<Elem> els = t == 'n' ? db.nodes(l) : t == 'w' ? db.ways(l) : db.relations(l);
                if (els.size() < new HashSet<>(l).size()) throw new ApiError(404, "One or more of the " + s0 + " were not found");
                text(ex, 200, ctype, json ? Osm.jsonDoc(els, db, null) : Osm.xmlDoc(els, db, null));
                return;
            }
            case "changeset": changeset(ex, seg, method, json, ctype); return;
            case "changesets": {
                requireRead(ex);
                List<GeoDb.Changeset> l = new ArrayList<>();
                String u = q.get("user");
                if (u != null) { try { l = db.changesetsByUser(Long.parseLong(u), 100); } catch (NumberFormatException e) { throw new ApiError(400, "Bad user id"); } }
                if (json) { StringBuilder b = new StringBuilder("{\"version\":\"0.6\",\"generator\":\"" + Version.GENERATOR + "\",\"changesets\":["); for (int i = 0; i < l.size(); i++) { if (i > 0) b.append(','); b.append(Osm.changesetJson(l.get(i), db)); } text(ex, 200, ctype, b.append("]}").toString()); }
                else { StringBuilder b = new StringBuilder(Osm.HEAD + Osm.OSM_OPEN); for (GeoDb.Changeset c : l) Osm.changesetXml(b, c, db, true); text(ex, 200, ctype, b.append("</osm>\n").toString()); }
                return;
            }
            case "user": case "users": userApi(ex, seg, method, json, ctype, q); return;
            case "permissions": {
                Accounts.User u = principal(ex);
                List<String> perms = new ArrayList<>();
                if (u != null) { perms.add("allow_read_prefs"); perms.add("allow_write_prefs"); if (u.canEdit()) { perms.add("allow_write_api"); perms.add("allow_write_notes"); } }
                if (json) text(ex, 200, ctype, "{\"version\":\"0.6\",\"generator\":\"" + Version.GENERATOR + "\",\"permissions\":" + Json.compact(perms) + "}");
                else { StringBuilder b = new StringBuilder(Osm.HEAD + Osm.OSM_OPEN + "  <permissions>\n"); for (String p : perms) b.append("    <permission name=\"").append(p).append("\"/>\n"); text(ex, 200, ctype, b.append("  </permissions>\n</osm>\n").toString()); }
                return;
            }
            case "notes": text(ex, 200, ctype, json ? "{\"type\":\"FeatureCollection\",\"features\":[]}" : Osm.HEAD + "<osm version=\"0.6\" generator=\"" + Version.GENERATOR + "\"/>\n"); return;
            default: throw new ApiError(404, "Not found: " + path);
        }
    }

    private static double[] parseBbox(String bb) {
        String[] p = bb.split(",");
        try {
            if (p.length != 4) throw new NumberFormatException();
            double[] b = {Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3])};
            if (b[0] > b[2] || b[1] > b[3]) throw new ApiError(400, "The minimum longitude or latitude is greater than the maximum");
            if (b[0] < -180 || b[2] > 180 || b[1] < -90 || b[3] > 90) throw new ApiError(400, "The latitudes must be between -90 and 90, longitudes between -180 and 180");
            return b;
        } catch (NumberFormatException e) { throw new ApiError(400, "The parameter bbox must be of the form min_lon,min_lat,max_lon,max_lat"); }
    }

    private String capabilities(boolean json) {
        if (json) return "{\"version\":0.6,\"generator\":\"" + Version.GENERATOR + "\",\"api\":{\"version\":{\"minimum\":\"0.6\",\"maximum\":\"0.6\"},\"area\":{\"maximum\":0.25},"
            + "\"note_area\":{\"maximum\":25},\"tracepoints\":{\"per_page\":5000},\"waynodes\":{\"maximum\":" + GeoDb.MAX_WAY_NODES + "},\"relationmembers\":{\"maximum\":32000},"
            + "\"changesets\":{\"maximum_elements\":" + GeoDb.MAX_CHANGESET_ELEMENTS + ",\"default_query_limit\":100,\"maximum_query_limit\":100},"
            + "\"notes\":{\"default_query_limit\":100,\"maximum_query_limit\":10000},\"timeout\":{\"seconds\":300},"
            + "\"status\":{\"database\":\"online\",\"api\":\"online\",\"gpx\":\"offline\"}},\"policy\":{\"imagery\":{\"blacklist\":[]}}}";
        return Osm.HEAD + "<osm version=\"0.6\" generator=\"" + Version.GENERATOR + "\">\n<api><version minimum=\"0.6\" maximum=\"0.6\"/><area maximum=\"0.25\"/>"
            + "<waynodes maximum=\"" + GeoDb.MAX_WAY_NODES + "\"/><changesets maximum_elements=\"" + GeoDb.MAX_CHANGESET_ELEMENTS + "\"/><timeout seconds=\"300\"/>"
            + "<status database=\"online\" api=\"online\" gpx=\"offline\"/></api><policy><imagery/></policy></osm>\n";
    }

    private void element(HttpExchange ex, String[] seg, String method, boolean json, String ctype) throws Exception {
        requireRead(ex);
        if (!method.equals("GET")) throw new ApiError(405, "Single-element edits are not supported; upload a changeset (POST /api/0.6/changeset/ID/upload)");
        char t = Elem.typeChar(seg[0]);
        if (seg.length < 2) throw new ApiError(404, "Missing id");
        long id;
        try { id = Long.parseLong(seg[1]); } catch (NumberFormatException e) { throw new ApiError(400, "Bad id " + seg[1]); }
        String sub = seg.length > 2 ? seg[2] : "";
        List<Elem> out = new ArrayList<>();
        if (sub.equals("history")) {
            out = db.history(t, id);
            if (out.isEmpty()) throw new ApiError(404, seg[0] + " " + id + " not found");
        } else if (sub.equals("relations")) {
            out = db.relations(db.relationsUsing(t, id));
        } else if (sub.equals("ways") && t == 'n') {
            out = db.ways(db.waysUsingNode(id));
        } else if (!sub.isEmpty() && !sub.equals("full")) {
            int ver;
            try { ver = Integer.parseInt(sub); } catch (NumberFormatException e) { throw new ApiError(404, "Not found"); }
            for (Elem e : db.history(t, id)) if (e.version == ver) out.add(e);
            if (out.isEmpty()) throw new ApiError(404, seg[0] + " " + id + " version " + ver + " not found");
        } else {
            Elem e = db.get(t, id);
            if (e == null) throw new ApiError(404, "The " + seg[0] + " with the id " + id + " was not found");
            if (!e.visible) throw new ApiError(410, "The " + seg[0] + " with the id " + id + " has been deleted");
            if (sub.equals("full")) {
                if (t == 'n') throw new ApiError(404, "Not found");
                Set<Long> nodeIds = new TreeSet<>(), wayIds = new TreeSet<>();
                if (t == 'w') for (long n : e.nodes) nodeIds.add(n);
                else for (Elem.Member m : e.members) { if (m.type() == 'n') nodeIds.add(m.ref()); else if (m.type() == 'w') wayIds.add(m.ref()); }
                List<Elem> ways = db.ways(wayIds);
                for (Elem w : ways) for (long n : w.nodes) nodeIds.add(n);
                for (Elem n : db.nodes(nodeIds)) if (n.visible) out.add(n);
                for (Elem w : ways) if (w.visible) out.add(w);
                out.add(e);
            } else out.add(e);
        }
        text(ex, 200, ctype, json ? Osm.jsonDoc(out, db, null) : Osm.xmlDoc(out, db, null));
    }

    private Map<String, String> changesetTags(String xml) {
        Map<String, String> tags = new LinkedHashMap<>();
        if (xml == null || xml.isBlank()) return tags;
        org.w3c.dom.NodeList l = GeoDb.parseXml(xml).getElementsByTagName("tag");
        for (int i = 0; i < l.getLength(); i++) { org.w3c.dom.Element e = (org.w3c.dom.Element) l.item(i); tags.put(e.getAttribute("k"), e.getAttribute("v")); }
        return tags;
    }

    private void changeset(HttpExchange ex, String[] seg, String method, boolean json, String ctype) throws Exception {
        if (seg.length == 2 && seg[1].equals("create") && method.equals("PUT")) {
            Accounts.User u = requireWrite(ex);
            long id = db.createChangeset(u.id(), changesetTags(body(ex)));
            text(ex, 200, "text/plain", String.valueOf(id));
            return;
        }
        if (seg.length < 2) throw new ApiError(404, "Not found");
        long id;
        try { id = Long.parseLong(seg[1]); } catch (NumberFormatException e) { throw new ApiError(400, "Bad changeset id"); }
        String sub = seg.length > 2 ? seg[2] : "";
        if (sub.isEmpty() && method.equals("GET")) {
            requireRead(ex);
            GeoDb.Changeset c = db.changeset(id);
            if (c == null) throw new ApiError(404, "Changeset " + id + " not found");
            if (json) text(ex, 200, ctype, "{\"version\":\"0.6\",\"generator\":\"" + Version.GENERATOR + "\",\"elements\":[" + Osm.changesetJson(c, db) + "]}");
            else { StringBuilder b = new StringBuilder(Osm.HEAD + Osm.OSM_OPEN); Osm.changesetXml(b, c, db, true); text(ex, 200, ctype, b.append("</osm>\n").toString()); }
            return;
        }
        if (sub.isEmpty() && method.equals("PUT")) {
            Accounts.User u = requireWrite(ex);
            db.updateChangesetTags(id, u.id(), changesetTags(body(ex)));
            StringBuilder b = new StringBuilder(Osm.HEAD + Osm.OSM_OPEN); Osm.changesetXml(b, db.changeset(id), db, true);
            text(ex, 200, "text/xml", b.append("</osm>\n").toString());
            return;
        }
        if (sub.equals("close") && method.equals("PUT")) { db.closeChangeset(id, requireWrite(ex).id()); send(ex, 200, "text/plain", new byte[0]); return; }
        if (sub.equals("upload") && method.equals("POST")) {
            Accounts.User u = requireWrite(ex);
            String ub = body(ex);
            if (DEBUG) try { Files.writeString(Paths.get(System.getProperty("java.io.tmpdir"), "last-upload.xml"), ub); } catch (IOException ignored) {}
            if (DEBUG) System.err.println("[upload-body] ctype=" + ex.getRequestHeaders().getFirst("Content-Type") + " enc=" + ex.getRequestHeaders().getFirst("Content-Encoding") + " len=" + ub.length() + " head=" + ub.substring(0, Math.min(260, ub.length())).replace("\n", "\\n"));
            List<GeoDb.DiffEntry> d = db.upload(id, u.id(), ub);
            text(ex, 200, "text/xml", Osm.diffXml(d));
            return;
        }
        throw new ApiError(404, "Not found");
    }

    private void userApi(HttpExchange ex, String[] seg, String method, boolean json, String ctype, Map<String, String> q) throws Exception {
        if (seg[0].equals("users")) {
            requireRead(ex);
            List<Accounts.User> l = new ArrayList<>();
            for (String s : q.getOrDefault("users", "").split(",")) { if (s.isBlank()) continue; try { Accounts.User u = acc.byId(Long.parseLong(s.trim())); if (u != null) l.add(u); } catch (NumberFormatException ignored) {} }
            StringBuilder b = new StringBuilder();
            if (json) { b.append("{\"version\":\"0.6\",\"generator\":\"" + Version.GENERATOR + "\",\"users\":["); for (int i = 0; i < l.size(); i++) { if (i > 0) b.append(','); b.append("{\"user\":").append(userJson(l.get(i))).append('}'); } b.append("]}"); }
            else { b.append(Osm.HEAD + Osm.OSM_OPEN); for (Accounts.User u : l) b.append(userXml(u)); b.append("</osm>\n"); }
            text(ex, 200, ctype, b.toString());
            return;
        }
        if (seg.length >= 2 && seg[1].equals("preferences")) {
            Accounts.User u = principal(ex);
            if (u == null) throw new ApiError(401, "Couldn't authenticate you");
            if (method.equals("GET")) text(ex, 200, ctype, json ? "{\"version\":\"0.6\",\"generator\":\"" + Version.GENERATOR + "\",\"preferences\":{}}" : Osm.HEAD + Osm.OSM_OPEN + "  <preferences/>\n</osm>\n");
            else send(ex, 200, "text/plain", new byte[0]);
            return;
        }
        Accounts.User u;
        if (seg.length >= 2 && seg[1].equals("details")) { u = principal(ex); if (u == null) throw new ApiError(401, "Couldn't authenticate you"); }
        else {
            requireRead(ex);
            try { u = acc.byId(Long.parseLong(seg[1])); } catch (NumberFormatException e) { throw new ApiError(400, "Bad user id"); }
            if (u == null) throw new ApiError(404, "User not found");
        }
        text(ex, 200, ctype, json ? "{\"version\":\"0.6\",\"generator\":\"" + Version.GENERATOR + "\",\"user\":" + userJson(u) + "}" : Osm.HEAD + Osm.OSM_OPEN + userXml(u) + "</osm>\n");
    }

    private long csCount(long uid) { try { return db.changesetsByUser(uid, 100).size(); } catch (SQLException e) { return 0; } }

    private String userJson(Accounts.User u) {
        List<String> roles = new ArrayList<>();
        if (u.isAdmin()) roles.add("administrator");
        if (u.isAdmin() || u.role().equals("moderator")) roles.add("moderator");
        return "{\"id\":" + u.id() + ",\"display_name\":" + Json.compact(u.name()) + ",\"account_created\":\"" + Osm.ts(u.created()) + "\",\"description\":\"\","
            + "\"contributor_terms\":{\"agreed\":true,\"pd\":false},\"roles\":" + Json.compact(roles) + ",\"changesets\":{\"count\":" + csCount(u.id()) + "},"
            + "\"traces\":{\"count\":0},\"blocks\":{\"received\":{\"count\":0,\"active\":0}},\"languages\":[\"en\"],\"messages\":{\"received\":{\"count\":0,\"unread\":0},\"sent\":{\"count\":0}}}";
    }

    private String userXml(Accounts.User u) {
        return "  <user id=\"" + u.id() + "\" display_name=\"" + Osm.esc(u.name()) + "\" account_created=\"" + Osm.ts(u.created()) + "\">\n    <description></description>\n"
            + "    <contributor-terms agreed=\"true\" pd=\"false\"/>\n    <roles>" + (u.isAdmin() ? "<administrator/>" : "") + (u.isAdmin() || u.role().equals("moderator") ? "<moderator/>" : "") + "</roles>\n"
            + "    <changesets count=\"" + csCount(u.id()) + "\"/>\n    <traces count=\"0\"/>\n    <blocks><received count=\"0\" active=\"0\"/></blocks>\n  </user>\n";
    }
}
