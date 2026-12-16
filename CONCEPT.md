# Concept Mode implementation map

| Existing entry point | Extension and data flow |
|---|---|
| Launcher.newPlanet, PlanetManager.create, PlanetMeta | Append concept to built-in choices before mod presets. Preserve planet ID, directory, accounts, planet.json and backup lifecycle. Use EarthImporter.load and ocean-world handling for the bundled Natural Earth coastlines and borders. |
| Pages.viewer, TileRenderer, CartoRenderer | Keep Leaflet and Web Mercator tiles. Reuse the database change notification to invalidate tiles. Credit OSM on concept maps. |
| Pages.editor, prepare_web.py | Keep the pinned iD instance and its same-origin API patch. A concept-only toolbar reads the geographic extent from iD, checks pending edits and refreshes the current view after import. |
| PlanetRuntime.route, Accounts | Add POST /concept/import?bbox=west,south,east,north with requireWrite. Scope to the active concept planet. Return JSON errors for limits, upstream and validation failures. |
| New ConceptImport, TerritoryBackup.query and element | Validate WGS84 bounds and area, send a server-built read-only Overpass query, expand descendants, check completeness and translate to Elem. Never accept a client-supplied query or destination. |
| GeoDb.Bulk, bulkLoad | Allocate local IDs before resolving links. Insert original JSON and source-to-local mappings alongside current and version-one history rows in one transaction. Record extent, licence, time and changeset. Clear provenance on map erase. |
| GeoDb.upload, Osm, PlanetRuntime /api/0.6 | Keep map reads, changeset creation, diff upload, version checks, tombstones and history. Imported rows have a source mapping, modified imports have local version above one. Unmapped edits are local. Natural Earth has its own initial changeset. All layers display together. |
| New ConceptTest and Windows workflow | Exercise local transactions, dependency remapping, duplicate areas, deletion, conflicts, failure and database reopen using deterministic data. |

Imports commit a baseline immediately. Save in iD commits subsequent edits locally. Repeating an import keeps the first snapshot, including local deletions. A new object requiring a deleted dependency must fail atomically.

## Using Concept Mode

Choose **New planet → Concept Mode**, open the map, zoom to a street and click **Edit**. In iD, click **Import from OpenStreetMap**. The visible area is sent to overpass-api.de. If that service fails or returns incomplete data, Realms retries the same read-only query once on overpass.private.coffee. Only a bounding box and read-only query leave the planet through this importer. The local map data remains available offline.

Save pending edits before importing. To plan a tunnel, draw a line in iD and set highway=proposed, proposed=motorway, tunnel=yes and layer=-1. Save to the local realm. Normal undo and redo apply to edits. Imports are committed separately, so take a planet backup before importing if you want to roll back the entire area.

The default limits are 4 km², 50,000 objects including dependencies and a response below 16 MiB. The first two are configurable with JVM properties realms.concept.maxKm2 and realms.concept.maxObjects. Large route or boundary relations may exceed limits even in small views. No partial import is saved. Viewports crossing the date line must be imported one side at a time.

Imported data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), available under the Open Database License 1.0. Keep the attribution and licence with redistributed data.
