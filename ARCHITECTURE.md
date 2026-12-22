# OpenStreetMap Realms 1.3.0 - architecture

One application, independent planets, no Docker, no external database, no terminal.

## Modules (package `realms`, one JAR + H2)

| Module | File(s) | Responsibility | Depends on |
|---|---|---|---|
| Launcher UI | `Launcher`, `Main` | Create/open/close/manage planets; status, CPU/RAM/disk. **No engine logic.** | PlanetManager, PlanetRuntime |
| Planet management | `PlanetManager`, `PlanetMeta`, `Dirs` | Planet folders, `planet.json`, duplicate/rename/delete/backup/restore/reset. Never touches a running planet. | GeoDb (create/reset only) |
| Planet runtime | `PlanetRuntime`, `Pages` | One embedded HTTP server per open planet (`com.sun.net.httpserver`, localhost only). Routing, auth gate, OAuth2, tiles, static files. | GeoDb, Accounts, TileRenderer |
| Geographic database | `GeoDb`, `Elem` | Nodes/ways/relations/tags, full history, changesets, diff upload with conflict handling, bbox queries. | H2 |
| Accounts | `Accounts` | Users, PBKDF2 passwords, roles, tokens. No email. | GeoDb |
| Tile rendering | `TileRenderer` | 256px raster tiles drawn straight from the database (Java2D). | GeoDb |
| OSM formats | `Osm`, `Json` | OSM 0.6 XML/JSON serialisation. | - |
| Earth preset | `Shapefile`, `EarthImporter` | Reads Natural Earth shapefiles and bulk-loads them as ordinary, editable OSM data. | GeoDb (bulk loader) |

The launcher can be replaced (JavaFX, web UI, headless `--serve`) without touching the engine.

## Planet format v1 (`%APPDATA%\OpenStreetMap Realms\planets\<id>\`)
```
planet.json   name, type, engineVersion, format, accessMode, registration, port, start view, memory
db/           H2 database (nodes, ways, way_nodes, relations, rel_members, *_hist, changesets, users, tokens, meta)
tilecache/    rendered tiles, wiped on every commit (marker file .version)
backups/      zip snapshots (db + planet.json)
logs/
```
Planet data lives outside the install folder, so replacing the program never touches it.
A planet remembers its `engineVersion`; opening it with a different engine makes an automatic backup first.
There are no schema migrations yet - none have been needed.

## HTTP surface of a running planet
- `/` map viewer (Leaflet) - `/edit/` iD - `/connect` JOSM details - `/login` `/register` `/logout` - `/changeset/{id}` - `/status.json`
- `/tiles/{z}/{x}/{y}.png` (ETag = data version; no-cache so edits show on refresh)
- OSM API 0.6 (XML, and `.json` where iD needs it): `capabilities`, `map`, `node|way|relation/{id}[/full|/history|/relations|/ways|/{version}]`, `nodes|ways|relations?...`,
  `changeset/create`, `changeset/{id}` (GET/PUT), `changeset/{id}/close`, `changeset/{id}/upload` (osmChange, optionally gzip), `changesets?user=`,
  `user/details`, `user/{id}`, `users`, `permissions`, `user/preferences` (stub), `notes` (empty stub)
- OAuth2 authorization-code + PKCE (S256): `/oauth2/authorize`, `/oauth2/token` - Basic auth also accepted (JOSM)
- Not implemented: single-element PUT/DELETE, GPX, notes, changeset discussion

## Planet types
- **Sandbox** - endless land, no ocean. **Endless ocean** - ocean everywhere; closed `natural=coastline` rings (land on the left) become land.
- **Earth** - Endless ocean + Natural Earth 1:50m (public domain) imported as real data: land as `natural=coastline` (1,422 rings split into <=2000-node ways, as OSM does),
  lakes (`natural=water`), rivers (`waterway=river`), land borders (`boundary=administrative`, `admin_level=2`), country names and cities (`place=*`, with population).
  About 124k nodes / 3.1k ways, built in ~8 s. It is normal map data: edit it in iD, move a coastline, add a country.
- Random and Imported/custom planets: not implemented.

## How tiles stay up to date
1. Every save reports exactly what changed (`GeoDb.Dirty`: bounding boxes of touched nodes, of ways before AND after, plus flags).
2. **INSTANT mode (default):** the affected cached tiles are deleted the moment the save commits (only tiles within ~160 px of the change, at every zoom),
   so the next request redraws them. Edits to relations/multipolygons or coastlines clear the whole cache, because their effect is not local.
3. **MINUTE mode:** the same invalidation is queued and applied once a minute (and on close). Chosen per planet in Manage > Planet settings.
4. Tiles carry a per-tile ETag (file time + size): unchanged tiles answer 304; changed tiles are re-fetched.
5. The web map long-polls `/status.json?since=<tileVersion>` and is released the instant tiles are invalidated (~0.1 s measured in Firefox);
   it then switches to a versioned tile URL, because browsers reuse already-loaded images even for `no-cache` responses.
iD does not auto-refresh its background tiles; it shows your edits as live vector data, and the background updates on the next map move/reload.

## Access model
`accessMode`: PRIVATE (login to read anything) / PUBLIC (anyone reads, login to edit) / OPEN (anyone edits as "guest").
Roles: admin, moderator, mapper (edit), viewer (read-only). `registration`: OPEN / CLOSED.

## Validation evidence (what was actually measured/run)
- **H2 2.2.220**: 1,000,000 nodes inserted in ~38 s; bbox queries 0.4-3.3 ms; 4 concurrent reader threads ~100k queries / 2 s.
  File size 630 MB uncompacted -> **34 MB** with `SHUTDOWN COMPACT` (1.3 s). Historical benchmark only. Current builds use H2 2.4.240, checkpoint and shut down without a forced full rewrite.
  SQLite JDBC could not be validated: the only copy obtainable here has no Windows natives.
- **JavaFX**: not obtainable for Windows in this build environment (no Maven Central / Gluon access) -> Swing launcher.
- **Automated**: `DbTest` (database layer), `Milestone1Test` (full flow over HTTP), `RenderTest`/`LauncherShot` (visual checks).
- **Earth preset** (`EarthTest`): 12/12 reference locations (Paris, Sahara, Siberia, Australia, Greenland, Antarctica, Brazil, four oceans, Gulf of Mexico) render as the correct land/sea; Lake Superior is water;
  z5 tiles ~50 ms. **Tile updates**: an edit near Paris refreshes that tile at once while a Tokyo tile stays cached (304); a coastline edit refreshes the world tile; MINUTE mode serves the cached tile until the flush.
  **Real Firefox**: the web map re-requests tiles 0.13 s after a save. That run also found a real bug (browser image reuse, fixed above).
- **Real iD 2.42.3 in headless Firefox** (`tools/id_e2e.py`): OAuth popup login -> draw road + building -> Save -> server stores 6 nodes + 2 ways, changeset closed.
  This found and fixed two bugs the simulated tests could not: iD sends gzip-compressed uploads; deletes in osmChange carry no coordinates.
- **Windows runtime**: the bundled Temurin 21 JRE starts under Wine. The application itself could not be exercised under Wine (Wine lacks a Windows
  network-adapter API the JDK calls while seeding SecureRandom). **Not yet run on real Windows.**

## Known limits / next work (not claimed as done)
Random / Imported planets and OSM XML import/export; finer Earth data (1:10m) and Earth names beyond English; relations for countries (borders are plain ways); multiple engine versions + in-app updater; Realms (remote); web admin UI;
LAN access + TLS; JOSM OAuth2 setup wizard; real OpenStreetMap Carto styling (needs a Mapnik-class renderer or vector tiles + MapLibre);
coastline or multipolygon edits still clear the whole tile cache (selective invalidation covers ordinary nodes/ways); way-index rebuild is O(ways) per commit (fine for small planets);
iD strings outside the save flow and in non-English locales still mention OpenStreetMap.

## Decisions that need your sign-off before the planet format is frozen
1. **Database**: H2 (validated, pure Java) vs SQLite (candidate, unvalidated for Windows here). Recommendation: keep H2.
2. **Tile style**: Carto-*inspired* Java2D rasters (works now, ships as one JAR) vs true Carto via Mapnik (native/C++, breaks "one Java app") vs
   vector tiles + MapLibre with a Carto-like style (best long-term scaling and custom styles, more work).
3. **UI toolkit**: Swing now (verified) vs JavaFX (needs OpenJFX for Windows bundled by a Windows build machine / CI).
4. **Packaging**: full Temurin JRE (~130 MB unpacked) vs `jlink` trimmed runtime (needs a Windows/CI build step).
5. **Version number**: this build is 1.3.0 (previous milestone: 1.2.0). Planets from 1.2.0 are backed up automatically, then opened by 1.3.0 (planet format unchanged: 1).
