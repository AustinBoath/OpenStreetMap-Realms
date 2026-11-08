package realms;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;

/** Milestone 1, end to end over real HTTP: create planet, start, log in like iD, edit, render, close, reopen, verify. */
public class Milestone1Test {
    static int fails = 0;
    static HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    static String base;

    static void check(boolean ok, String what) { System.out.println((ok ? "  PASS  " : "  FAIL  ") + what); if (!ok) fails++; }

    static HttpResponse<byte[]> req(String method, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path));
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        for (int i = 0; i < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    static String str(HttpResponse<byte[]> r) { return new String(r.body(), StandardCharsets.UTF_8); }

    static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    /** The same OAuth2 + PKCE dance iD performs. Returns a bearer token. */
    static String oauthLogin(String user, String pass) throws Exception {
        String verifier = "v" + UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes()));
        String redirect = base + "/edit/land.html";
        String common = "client_id=realms-id&redirect_uri=" + enc(redirect) + "&response_type=code&scope=" + enc("read_prefs write_api") + "&state=xyz&code_challenge=" + challenge + "&code_challenge_method=S256";
        HttpResponse<byte[]> page = req("GET", "/oauth2/authorize?" + common, null);
        check(page.statusCode() == 200 && str(page).contains("Sign in"), "authorize page shows a login form (no email field)");
        HttpResponse<byte[]> post = req("POST", "/oauth2/authorize", common + "&action=login&username=" + enc(user) + "&password=" + enc(pass), "Content-Type", "application/x-www-form-urlencoded");
        String loc = post.headers().firstValue("Location").orElse("");
        Matcher m = Pattern.compile("[?&]code=([^&]+)").matcher(loc);
        if (post.statusCode() != 302 || !m.find()) return null;
        check(loc.startsWith(redirect) && loc.contains("state=xyz"), "authorize redirects back to the editor with code+state");
        String code = URLDecoder(m.group(1));
        HttpResponse<byte[]> bad = req("POST", "/oauth2/token?grant_type=authorization_code&code=" + enc(code) + "&redirect_uri=" + enc(redirect) + "&client_id=realms-id&code_verifier=wrong", null);
        check(bad.statusCode() == 400, "token exchange with a wrong PKCE verifier is refused");
        // the failed attempt consumed the code; log in again for a clean one
        post = req("POST", "/oauth2/authorize", common + "&action=login&username=" + enc(user) + "&password=" + enc(pass), "Content-Type", "application/x-www-form-urlencoded");
        m = Pattern.compile("[?&]code=([^&]+)").matcher(post.headers().firstValue("Location").get());
        m.find();
        HttpResponse<byte[]> tok = req("POST", "/oauth2/token?grant_type=authorization_code&code=" + enc(URLDecoder(m.group(1))) + "&redirect_uri=" + enc(redirect) + "&client_id=realms-id&code_verifier=" + verifier, null);
        Matcher t = Pattern.compile("\"access_token\":\"([^\"]+)\"").matcher(str(tok));
        return t.find() ? t.group(1) : null;
    }

    static String URLDecoder(String s) { return java.net.URLDecoder.decode(s, StandardCharsets.UTF_8); }

    static int nonBackground(byte[] png, int bg) throws Exception {
        BufferedImage im = ImageIO.read(new ByteArrayInputStream(png));
        int n = 0;
        for (int y = 0; y < im.getHeight(); y++) for (int x = 0; x < im.getWidth(); x++) if ((im.getRGB(x, y) & 0xFFFFFF) != bg) n++;
        return n;
    }

    public static void main(String[] a) throws Exception {
        Path root = Files.createTempDirectory("realms m1 ");
        PlanetManager pm = new PlanetManager(root);
        PlanetMeta meta = pm.create("Milestone World", "SANDBOX", "mapper1", "pw1234");
        meta.port = 2300 + new Random().nextInt(500);
        meta.accessMode = "PRIVATE";
        meta.save(pm.dir(meta.id));
        base = "http://localhost:" + meta.port;
        double lat = 12.0, lon = 34.0;

        System.out.println("== open planet");
        PlanetRuntime rt = new PlanetRuntime(meta, pm.dir(meta.id));
        rt.start();
        check(str(req("GET", "/health", null)).startsWith("OK"), "server answers on " + base);
        HttpResponse<byte[]> cap = req("GET", "/api/0.6/capabilities.json", null);
        check(cap.statusCode() == 200 && str(cap).contains("\"status\":{\"database\":\"online\",\"api\":\"online\""), "capabilities.json is open and says online");
        check(req("GET", "/api/0.6/map.json?bbox=33.99,11.99,34.01,12.01", null).statusCode() == 401, "PRIVATE planet: map refuses anonymous reads");
        check(req("GET", "/tiles/17/0/0.png", null).statusCode() == 401, "PRIVATE planet: tiles refuse anonymous reads");

        System.out.println("== log in the way iD does (OAuth2 + PKCE)");
        String bad = oauthLogin("mapper1", "nope");
        check(bad == null, "wrong password gets no token");
        String token = oauthLogin("mapper1", "pw1234");
        check(token != null, "got an access token");
        String auth = "Bearer " + token;
        HttpResponse<byte[]> ud = req("GET", "/api/0.6/user/details.json", null, "Authorization", auth);
        check(ud.statusCode() == 200 && str(ud).contains("\"display_name\":\"mapper1\"") && str(ud).contains("administrator"), "user/details.json identifies the admin");
        check(!str(ud).toLowerCase().contains("email"), "no email anywhere in user details");

        System.out.println("== draw a road and a building, save");
        HttpResponse<byte[]> csr = req("PUT", "/api/0.6/changeset/create", "<osm><changeset><tag k='created_by' v='iD test'/><tag k='comment' v='first edit'/></changeset></osm>", "Authorization", auth);
        long cs = Long.parseLong(str(csr).trim());
        check(csr.statusCode() == 200 && cs >= 1, "changeset " + cs + " opened");
        double d = 0.0004;
        String xml = "<osmChange version='0.6' generator='iD'><create>"
            + "<node id='-1' lat='" + lat + "' lon='" + (lon - d) + "' changeset='" + cs + "' version='0'/><node id='-2' lat='" + lat + "' lon='" + (lon + d) + "' changeset='" + cs + "' version='0'/>"
            + "<way id='-3' changeset='" + cs + "' version='0'><nd ref='-1'/><nd ref='-2'/><tag k='highway' v='primary'/><tag k='name' v='Milestone Road'/></way>"
            + "<node id='-4' lat='" + (lat + .0002) + "' lon='" + lon + "' changeset='" + cs + "'/><node id='-5' lat='" + (lat + .0002) + "' lon='" + (lon + .0002) + "' changeset='" + cs + "'/>"
            + "<node id='-6' lat='" + (lat + .0004) + "' lon='" + (lon + .0002) + "' changeset='" + cs + "'/><node id='-7' lat='" + (lat + .0004) + "' lon='" + lon + "' changeset='" + cs + "'/>"
            + "<way id='-8' changeset='" + cs + "' version='0'><nd ref='-4'/><nd ref='-5'/><nd ref='-6'/><nd ref='-7'/><nd ref='-4'/><tag k='building' v='yes'/></way>"
            + "</create></osmChange>";
        HttpResponse<byte[]> up = req("POST", "/api/0.6/changeset/" + cs + "/upload", xml, "Authorization", auth, "Content-Type", "text/xml");
        check(up.statusCode() == 200 && str(up).contains("<way old_id=\"-3\" new_id=\"1\" new_version=\"1\"/>"), "upload accepted, diffResult returned");
        check(req("PUT", "/api/0.6/changeset/" + cs + "/close", null, "Authorization", auth).statusCode() == 200, "changeset closed");
        HttpResponse<byte[]> noauth = req("POST", "/api/0.6/changeset/" + cs + "/upload", xml);
        check(noauth.statusCode() == 401, "upload without login refused (401)");

        // iD gzip-compresses its uploads (found by driving real iD in Firefox): regression test
        long csGz = Long.parseLong(str(req("PUT", "/api/0.6/changeset/create", "<osm><changeset/></osm>", "Authorization", auth)).trim());
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(bo)) { gz.write(("<osmChange><create><node id='-1' lat='" + (lat + .01) + "' lon='" + lon + "' changeset='" + csGz + "'/></create></osmChange>").getBytes()); }
        HttpResponse<byte[]> gzr = http.send(HttpRequest.newBuilder(URI.create(base + "/api/0.6/changeset/" + csGz + "/upload")).header("Authorization", auth).header("Content-Encoding", "gzip").header("Content-Type", "text/xml")
            .POST(HttpRequest.BodyPublishers.ofByteArray(bo.toByteArray())).build(), HttpResponse.BodyHandlers.ofByteArray());
        check(gzr.statusCode() == 200, "gzip-compressed upload (what iD sends) is accepted");

        System.out.println("== read it back");
        HttpResponse<byte[]> map = req("GET", "/api/0.6/map.json?bbox=" + (lon - .01) + "," + (lat - .01) + "," + (lon + .01) + "," + (lat + .01), null, "Authorization", auth);
        String mj = str(map);
        check(map.statusCode() == 200 && mj.contains("\"name\":\"Milestone Road\"") && mj.contains("\"building\":\"yes\""), "map.json contains the road and the building");
        HttpResponse<byte[]> full = req("GET", "/api/0.6/way/1/full", null, "Authorization", auth);
        check(full.statusCode() == 200 && str(full).contains("<nd ref=\"1\"/>") && str(full).split("<node ").length == 3, "way/1/full (xml) returns way + its 2 nodes");
        check(req("GET", "/api/0.6/map?bbox=0,0,5,5", null, "Authorization", auth).statusCode() == 400, "oversized bbox -> 400 like OSM");

        System.out.println("== render tiles");
        int z = 17;
        double n = 256.0 * (1 << z);
        int tx = (int) ((lon + 180) / 360 * n / 256), ty = (int) ((1 - Math.log(Math.tan(Math.toRadians(lat)) + 1 / Math.cos(Math.toRadians(lat))) / Math.PI) / 2 * n / 256);
        HttpResponse<byte[]> t1 = req("GET", "/tiles/" + z + "/" + tx + "/" + ty + ".png", null, "Authorization", auth);
        int bg = 0xf2efe9;
        int ink = nonBackground(t1.body(), bg);
        check(t1.statusCode() == 200 && ink > 800, "tile at the edit is not blank: " + ink + " non-background pixels (sandbox = land background)");
        HttpResponse<byte[]> far = req("GET", "/tiles/" + z + "/" + (tx + 40) + "/" + (ty + 40) + ".png", null, "Authorization", auth);
        check(nonBackground(far.body(), bg) == 0, "tile far away is plain land");
        String etag = t1.headers().firstValue("ETag").get();
        check(req("GET", "/tiles/" + z + "/" + tx + "/" + ty + ".png", null, "Authorization", auth, "If-None-Match", etag).statusCode() == 304, "conditional tile request -> 304");
        // a second edit invalidates
        long cs2 = Long.parseLong(str(req("PUT", "/api/0.6/changeset/create", "<osm><changeset/></osm>", "Authorization", auth)).trim());
        req("POST", "/api/0.6/changeset/" + cs2 + "/upload", "<osmChange><create><node id='-1' lat='" + (lat + .0006) + "' lon='" + (lon + .0003) + "' changeset='" + cs2 + "'><tag k='amenity' v='cafe'/><tag k='name' v='Corner Cafe'/></node></create></osmChange>", "Authorization", auth);
        HttpResponse<byte[]> t2 = req("GET", "/tiles/" + z + "/" + tx + "/" + ty + ".png", null, "Authorization", auth, "If-None-Match", etag);
        check(t2.statusCode() == 200 && !Arrays.equals(t1.body(), t2.body()), "after another edit the tile is re-rendered (cafe appears)");
        long ver = Long.parseLong(Pattern.compile("\"dataVersion\":(\\d+)").matcher(str(req("GET", "/status.json", null))).results().findFirst().get().group(1));
        System.out.println("   data version now " + ver);
        byte[] tileBefore = req("GET", "/tiles/" + z + "/" + tx + "/" + ty + ".png", null, "Authorization", auth).body();

        System.out.println("== roles and basic auth");
        rt.acc.create("viewer1", "viewpw", "viewer");
        String basic = "Basic " + Base64.getEncoder().encodeToString("viewer1:viewpw".getBytes());
        check(req("GET", "/api/0.6/map.json?bbox=33.99,11.99,34.01,12.01", null, "Authorization", basic).statusCode() == 200, "viewer can read using Basic auth (JOSM style)");
        check(req("PUT", "/api/0.6/changeset/create", "<osm><changeset/></osm>", "Authorization", basic).statusCode() == 403, "viewer cannot edit (403)");
        check(req("GET", "/register", null).statusCode() == 403, "registration CLOSED by default");

        System.out.println("== close planet, reopen from disk");
        rt.close();
        boolean down;
        try { req("GET", "/health", null); down = false; } catch (Exception e) { down = true; }
        check(down, "server is really stopped after close");
        PlanetRuntime rt2 = new PlanetRuntime(PlanetMeta.load(pm.dir(meta.id)), pm.dir(meta.id));
        rt2.start();
        String token2 = oauthLogin("mapper1", "pw1234");
        check(token2 != null, "can log in again after reopening");
        auth = "Bearer " + token2;
        map = req("GET", "/api/0.6/map.json?bbox=" + (lon - .01) + "," + (lat - .01) + "," + (lon + .01) + "," + (lat + .01), null, "Authorization", auth);
        mj = str(map);
        check(mj.contains("\"name\":\"Milestone Road\"") && mj.contains("\"building\":\"yes\"") && mj.contains("Corner Cafe"), "road, building and cafe all persisted");
        byte[] tileAfter = req("GET", "/tiles/" + z + "/" + tx + "/" + ty + ".png", null, "Authorization", auth).body();
        check(Arrays.equals(tileBefore, tileAfter), "tile renders identically after reopen");
        check(req("GET", "/api/0.6/changeset/" + cs, null, "Authorization", auth).statusCode() == 200, "edit history (changeset " + cs + ") persisted");
        rt2.close();
        PlanetManager.deleteTree(root);
        System.out.println(fails == 0 ? "MILESTONE 1 (headless) PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
