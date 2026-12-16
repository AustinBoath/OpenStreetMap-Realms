package realms;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;
import javax.xml.stream.*;

/**
 * Native OpenStreetMap API map downloader (JOSM-style).
 * Uses https://api.openstreetmap.org/api/0.6/map?bbox=west,south,east,north
 * with automatic bbox subdivision when the server rejects an area as too large,
 * retries, progress reporting, and in-memory section caching for the current import.
 */
final class OsmApiDownloader {
    static final String API = "https://api.openstreetmap.org/api/0.6/map";
    static final String UA = "OpenStreetMap-Realms/" + Version.APP + " (+https://github.com/AustinBoath/OpenStreetMap-Realms)";
    /** Soft limit used for proactive subdivision (~0.01 deg² keeps most urban boxes under the node limit). */
    static final double MAX_AREA_DEG2 = 0.01;
    static final int MAX_DEPTH = 18;
    static final int MAX_RETRIES = 4;
    static final Duration CONNECT = Duration.ofSeconds(15);
    static final Duration REQUEST = Duration.ofSeconds(90);

    interface Progress {
        void update(int completed, int total, int retries, String message);
    }

    record BBox(double west, double south, double east, double north) {
        double area() { return Math.max(0, east - west) * Math.max(0, north - south); }
        String key() {
            return String.format(Locale.ROOT, "%.7f,%.7f,%.7f,%.7f", west, south, east, north);
        }
        List<BBox> split() {
            double mx = (west + east) / 2, my = (south + north) / 2;
            return List.of(
                new BBox(west, south, mx, my),
                new BBox(mx, south, east, my),
                new BBox(west, my, mx, north),
                new BBox(mx, my, east, north)
            );
        }
    }

    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(CONNECT)
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();
    private final Map<String, String> cache = new ConcurrentHashMap<>();
    private final AtomicInteger completed = new AtomicInteger();
    private final AtomicInteger total = new AtomicInteger();
    private final AtomicInteger retries = new AtomicInteger();
    private final AtomicLong bytes = new AtomicLong();
    private volatile Progress progress = (c, t, r, m) -> {};

    void setProgress(Progress p) { this.progress = p != null ? p : (c, t, r, m) -> {}; }

    /** Download and merge all elements for the given bounds (west,south,east,north). */
    Map<ConceptImport.Key, ConceptImport.Item> download(double west, double south, double east, double north)
            throws IOException, InterruptedException {
        if (!(west >= -180 && west < east && east <= 180 && south >= -90 && south < north && north <= 90))
            throw new IllegalArgumentException("invalid bbox");
        // Handle 180th meridian by splitting (API does not support crossing it).
        List<BBox> roots = new ArrayList<>();
        if (west > east) { // should not happen with validated input
            roots.add(new BBox(west, south, 180, north));
            roots.add(new BBox(-180, south, east, north));
        } else {
            roots.add(new BBox(west, south, east, north));
        }
        List<BBox> plan = new ArrayList<>();
        for (BBox root : roots) plan(root, plan, 0);
        total.set(plan.size());
        completed.set(0);
        retries.set(0);
        progress.update(0, plan.size(), 0, "Downloading " + plan.size() + " section(s)…");

        Map<ConceptImport.Key, ConceptImport.Item> merged = new LinkedHashMap<>();
        List<BBox> failed = new ArrayList<>();
        for (BBox box : plan) {
            try {
                String xml = fetchSection(box, 0);
                parseAndMerge(xml, merged);
                completed.incrementAndGet();
                progress.update(completed.get(), total.get(), retries.get(),
                    "Downloaded " + completed.get() + "/" + total.get());
            } catch (TerritoryBackup.TooLarge large) {
                // Dynamic further split of this section
                if (!subdivideAndFetch(box, merged, 0)) failed.add(box);
            } catch (IOException e) {
                failed.add(box);
            }
            // Gentle rate limit: ~1 request / 1.1 s average to stay friendly to the public API.
            Thread.sleep(200);
        }
        if (!failed.isEmpty()) {
            // One more pass on failures
            for (BBox box : new ArrayList<>(failed)) {
                try {
                    String xml = fetchSection(box, 0);
                    parseAndMerge(xml, merged);
                    failed.remove(box);
                    completed.incrementAndGet();
                    progress.update(completed.get(), total.get(), retries.get(), "Retry ok " + box.key());
                } catch (Exception ignore) { /* leave in failed */ }
            }
        }
        if (!failed.isEmpty())
            throw new IOException("Import incomplete: " + failed.size() + " section(s) failed. No data imported. First failed area: " + failed.get(0).key());
        progress.update(completed.get(), total.get(), retries.get(),
            "Merge complete · " + merged.size() + " objects");
        return merged;
    }

    private void plan(BBox box, List<BBox> out, int depth) {
        if (depth >= MAX_DEPTH || box.area() <= MAX_AREA_DEG2) {
            out.add(box);
            return;
        }
        for (BBox part : box.split()) plan(part, out, depth + 1);
    }

    private boolean subdivideAndFetch(BBox box, Map<ConceptImport.Key, ConceptImport.Item> merged, int depth)
            throws InterruptedException {
        if (depth >= MAX_DEPTH) return false;
        boolean ok = true;
        for (BBox part : box.split()) {
            try {
                String xml = fetchSection(part, 0);
                parseAndMerge(xml, merged);
                completed.incrementAndGet();
                total.incrementAndGet();
                progress.update(completed.get(), total.get(), retries.get(), "Subdivided " + part.key());
            } catch (TerritoryBackup.TooLarge large) {
                ok &= subdivideAndFetch(part, merged, depth + 1);
            } catch (IOException e) {
                ok = false;
            }
            Thread.sleep(150);
        }
        return ok;
    }

    private String fetchSection(BBox box, int attempt) throws IOException, InterruptedException {
        String key = box.key();
        String cached = cache.get(key);
        if (cached != null) return cached;
        String url = API + "?bbox=" + key;
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
            .header("User-Agent", UA)
            .header("Accept", "application/xml, text/xml, */*")
            .header("Accept-Encoding", "gzip")
            .timeout(REQUEST)
            .GET()
            .build();
        HttpResponse<InputStream> resp;
        try {
            resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException | ConnectException e) {
            if (attempt < MAX_RETRIES) {
                retries.incrementAndGet();
                Thread.sleep(1000L * (1L << attempt));
                return fetchSection(box, attempt + 1);
            }
            throw new IOException("timeout/connect " + key, e);
        }
        int code = resp.statusCode();
        try (InputStream raw = resp.body()) {
            InputStream in = raw;
            String enc = resp.headers().firstValue("Content-Encoding").orElse("");
            if (enc.contains("gzip")) in = new GZIPInputStream(raw);
            byte[] data = in.readAllBytes();
            bytes.addAndGet(data.length);
            if (code == 400 || code == 509 || code == 413) {
                // Area too large / bandwidth / payload – caller will subdivide
                throw new TerritoryBackup.TooLarge("HTTP " + code);
            }
            if (code == 429 || code == 503) {
                if (attempt < MAX_RETRIES) {
                    retries.incrementAndGet();
                    long wait = resp.headers().firstValueAsLong("Retry-After").orElse(5L + attempt * 3L);
                    Thread.sleep(Math.min(60, wait) * 1000L);
                    return fetchSection(box, attempt + 1);
                }
                throw new IOException("HTTP " + code + " after retries");
            }
            if (code != 200) throw new IOException("HTTP " + code + " for " + key);
            String xml = new String(data, StandardCharsets.UTF_8);
            if (!xml.contains("<osm") && !xml.contains("<?xml"))
                throw new IOException("incomplete response for " + key);
            cache.put(key, xml);
            return xml;
        }
    }

    /** Parse OSM 0.6 XML (map export or .osm file). Coordinates are kept as-is. */
    static Map<ConceptImport.Key, ConceptImport.Item> parseOsmXml(String xml) throws IOException {
        Map<ConceptImport.Key, ConceptImport.Item> dest = new LinkedHashMap<>();
        parseAndMerge(xml, dest);
        return dest;
    }

    private static void parseAndMerge(String xml, Map<ConceptImport.Key, ConceptImport.Item> dest) throws IOException {
        try {
            XMLInputFactory factory = XMLInputFactory.newFactory();
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            XMLStreamReader r = factory.createXMLStreamReader(new StringReader(xml));
            Elem current = null;
            List<Long> nodes = null;
            List<Elem.Member> members = null;
            Map<String, String> tags = null;
            while (r.hasNext()) {
                int ev = r.next();
                if (ev == XMLStreamConstants.START_ELEMENT) {
                    String name = r.getLocalName();
                    switch (name) {
                        case "node" -> {
                            current = new Elem();
                            current.type = 'n';
                            current.id = Long.parseLong(attr(r, "id"));
                            current.version = Integer.parseInt(attr(r, "version", "1"));
                            current.changeset = Long.parseLong(attr(r, "changeset", "0"));
                            current.ts = parseTs(attr(r, "timestamp", null));
                            current.uid = Long.parseLong(attr(r, "uid", "0"));
                            current.visible = !"false".equals(attr(r, "visible", "true"));
                            if (current.visible) {
                                current.lat = e7(Double.parseDouble(attr(r, "lat")));
                                current.lon = e7(Double.parseDouble(attr(r, "lon")));
                                current.hasLoc = true;
                            }
                            tags = new LinkedHashMap<>();
                            nodes = null;
                            members = null;
                        }
                        case "way" -> {
                            current = new Elem();
                            current.type = 'w';
                            current.id = Long.parseLong(attr(r, "id"));
                            current.version = Integer.parseInt(attr(r, "version", "1"));
                            current.changeset = Long.parseLong(attr(r, "changeset", "0"));
                            current.ts = parseTs(attr(r, "timestamp", null));
                            current.uid = Long.parseLong(attr(r, "uid", "0"));
                            current.visible = !"false".equals(attr(r, "visible", "true"));
                            tags = new LinkedHashMap<>();
                            nodes = new ArrayList<>();
                            members = null;
                        }
                        case "relation" -> {
                            current = new Elem();
                            current.type = 'r';
                            current.id = Long.parseLong(attr(r, "id"));
                            current.version = Integer.parseInt(attr(r, "version", "1"));
                            current.changeset = Long.parseLong(attr(r, "changeset", "0"));
                            current.ts = parseTs(attr(r, "timestamp", null));
                            current.uid = Long.parseLong(attr(r, "uid", "0"));
                            current.visible = !"false".equals(attr(r, "visible", "true"));
                            tags = new LinkedHashMap<>();
                            nodes = null;
                            members = new ArrayList<>();
                        }
                        case "nd" -> {
                            if (nodes != null) nodes.add(Long.parseLong(attr(r, "ref")));
                        }
                        case "member" -> {
                            if (members != null) {
                                char t = switch (attr(r, "type")) {
                                    case "node" -> 'n';
                                    case "way" -> 'w';
                                    case "relation" -> 'r';
                                    default -> 'n';
                                };
                                members.add(new Elem.Member(t, Long.parseLong(attr(r, "ref")), attr(r, "role", "")));
                            }
                        }
                        case "tag" -> {
                            if (tags != null) {
                                String k = attr(r, "k");
                                String v = attr(r, "v");
                                if (k != null && v != null) tags.put(k, v);
                            }
                        }
                        default -> { /* bounds, osm, etc. */ }
                    }
                } else if (ev == XMLStreamConstants.END_ELEMENT) {
                    String name = r.getLocalName();
                    if (current != null && (name.equals("node") || name.equals("way") || name.equals("relation"))) {
                        current.tags = tags != null ? tags : Map.of();
                        if (nodes != null) current.nodes = nodes.stream().mapToLong(Long::longValue).toArray();
                        if (members != null) current.members = members;
                        // Snapshot as compact JSON for concept_sources (reuse existing store path)
                        String snapshot = toSnapshot(current);
                        ConceptImport.Key key = new ConceptImport.Key(current.type, current.id);
                        dest.putIfAbsent(key, new ConceptImport.Item(current, snapshot));
                        current = null;
                    }
                }
            }
            r.close();
        } catch (XMLStreamException | NumberFormatException e) {
            throw new IOException("XML parse failed", e);
        }
    }

    private static String attr(XMLStreamReader r, String name) {
        String v = r.getAttributeValue(null, name);
        if (v == null) throw new NumberFormatException("missing @" + name);
        return v;
    }
    private static String attr(XMLStreamReader r, String name, String def) {
        String v = r.getAttributeValue(null, name);
        return v != null ? v : def;
    }
    private static int e7(double d) { return (int) Math.round(d * 1e7); }
    private static long parseTs(String s) {
        if (s == null || s.isEmpty()) return System.currentTimeMillis() / 1000;
        try { return java.time.Instant.parse(s).getEpochSecond(); }
        catch (Exception e) { return System.currentTimeMillis() / 1000; }
    }
    private static String toSnapshot(Elem e) {
        // Minimal JSON sufficient for concept_sources and decode path
        StringBuilder b = new StringBuilder(128);
        b.append("{\"type\":\"").append(e.typeName()).append("\",\"id\":").append(e.id);
        if (e.type == 'n' && e.hasLoc)
            b.append(",\"lat\":").append(e.lat / 1e7).append(",\"lon\":").append(e.lon / 1e7);
        if (e.type == 'w' && e.nodes != null) {
            b.append(",\"nodes\":[");
            for (int i = 0; i < e.nodes.length; i++) { if (i > 0) b.append(','); b.append(e.nodes[i]); }
            b.append(']');
        }
        if (e.type == 'r' && e.members != null) {
            b.append(",\"members\":[");
            for (int i = 0; i < e.members.size(); i++) {
                Elem.Member m = e.members.get(i);
                if (i > 0) b.append(',');
                b.append("{\"type\":\"").append(Elem.typeName(m.type())).append("\",\"ref\":").append(m.ref())
                    .append(",\"role\":\"").append(Osm.esc(m.role())).append("\"}");
            }
            b.append(']');
        }
        if (e.tags != null && !e.tags.isEmpty()) {
            b.append(",\"tags\":{");
            boolean first = true;
            for (var t : e.tags.entrySet()) {
                if (!first) b.append(',');
                first = false;
                Json.quote(b, t.getKey()); b.append(':'); Json.quote(b, t.getValue());
            }
            b.append('}');
        }
        b.append('}');
        return b.toString();
    }
}
