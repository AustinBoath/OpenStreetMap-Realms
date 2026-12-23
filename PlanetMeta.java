package realms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** planet.json - everything that is configuration rather than map data. */
final class PlanetMeta {
    String id, name;
    volatile String websiteLogo = ""; // base64 PNG, empty follows the realm name
    String type = "SANDBOX";              // SANDBOX | ENDLESS_OCEAN | EARTH   (RANDOM / CUSTOM later)
    String engineVersion = Version.ENGINE;
    int format = Version.FORMAT;
    boolean autoLogin = false;
    String accessMode = "PRIVATE";        // PRIVATE: login to read | PUBLIC: anyone reads, login to edit | OPEN: anyone edits
    String registration = "CLOSED";       // OPEN: visitors may create accounts | CLOSED: admin creates them
    long created = System.currentTimeMillis() / 1000;
    int port = 2014;
    double lat = 0, lon = 0;
    int zoom = 4;
    long seed = 0;
    int memoryMb = 512;
    String tileUpdate = "INSTANT";        // INSTANT: tiles refresh right after every save | MINUTE: changes are applied to the tile cache once a minute

    static PlanetMeta load(Path dir) throws IOException {
        Map<String, Object> m = Json.parseObject(Files.readString(dir.resolve("planet.json"), StandardCharsets.UTF_8));
        PlanetMeta p = new PlanetMeta();
        p.id = dir.getFileName().toString();
        p.name = str(m, "name", p.id);
        p.websiteLogo = str(m,"websiteLogo","");
        if(p.websiteLogo.length()>200000 || !p.websiteLogo.matches("iVBORw0KGgo[A-Za-z0-9+/]*={0,2}")) p.websiteLogo="";
        p.shoreBackup = Boolean.TRUE.equals(m.get("shoreBackup"));
        p.type = str(m, "type", p.type);
        p.engineVersion = str(m, "engineVersion", p.engineVersion);
        p.format = (int) num(m, "format", p.format);
        p.autoLogin = Boolean.TRUE.equals(m.get("autoLogin"));
        p.accessMode = str(m, "accessMode", p.accessMode);
        p.registration = str(m, "registration", p.registration);
        p.created = (long) num(m, "created", p.created);
        p.port = (int) num(m, "port", p.port);
        p.lat = num(m, "lat", p.lat);
        p.lon = num(m, "lon", p.lon);
        p.zoom = (int) num(m, "zoom", p.zoom);
        p.seed = (long) num(m, "seed", p.seed);
        p.memoryMb = (int) num(m, "memoryMb", p.memoryMb);
        p.tileUpdate = str(m, "tileUpdate", p.tileUpdate);
        return p;
    }

    void save(Path dir) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        if(!websiteLogo.isEmpty())m.put("websiteLogo",websiteLogo);
        m.put("type", type);
        if(minecraft())m.put("shoreBackup",shoreBackup);
        m.put("engineVersion", engineVersion);
        m.put("format", (long) format);
        m.put("autoLogin", autoLogin);
        m.put("accessMode", accessMode);
        m.put("registration", registration);
        m.put("created", created);
        m.put("port", (long) port);
        m.put("lat", lat);
        m.put("lon", lon);
        m.put("zoom", (long) zoom);
        m.put("seed", seed);
        m.put("memoryMb", (long) memoryMb);
        m.put("tileUpdate", tileUpdate);
        Path tmp = dir.resolve("planet.json.tmp");
        Files.writeString(tmp, Json.write(m), StandardCharsets.UTF_8);
        Files.move(tmp, dir.resolve("planet.json"), StandardCopyOption.REPLACE_EXISTING);
    }

    private static String str(Map<String, Object> m, String k, String d) { Object o = m.get(k); return o == null ? d : o.toString(); }

    private static double num(Map<String, Object> m, String k, double d) { Object o = m.get(k); return o instanceof Number ? ((Number) o).doubleValue() : d; }

    boolean shoreBackup;
    boolean minecraft() { return "MINECRAFT".equals(type); }
    boolean concept() { return "concept".equals(type); }
    boolean isOceanWorld() { return minecraft() || concept() || "ENDLESS_OCEAN".equals(type) || "EARTH".equals(type) || type.startsWith("RANDOM_"); }
}
