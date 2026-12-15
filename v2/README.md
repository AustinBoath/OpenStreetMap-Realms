# Realms 2.0 development foundation

This directory is an experimental replacement, not a production release. The Java engine remains unchanged.

## Upstream engine
Use https://github.com/openstreetmap/openstreetmap-website and https://github.com/openstreetmap-carto/openstreetmap-carto at reviewed, immutable commit IDs. Preserve upstream licences and attribution. Bundle Ruby, PostgreSQL/PostGIS, osm2pgsql, Mapnik, fonts and assets in platform-specific packages. Do not fetch Earth coastline data for fictional planets. Configure local API, OAuth and tile URLs; never send fictional edits to public OSM.

## Implementation gates
1. Build and test the upstream Rails website and native dependencies on Windows x64, macOS arm64/x64 and Linux.
2. Implement managed per-planet process lifecycle, database initialization, loopback binding, credentials and health checks.
3. Implement initial render import and incremental edit synchronization with osm2pgsql, tile invalidation and custom-world land polygons.
4. Add Wails launcher, planet creation, backup/restore and portable logical database exports.
5. Migrate legacy H2 data with validation of IDs, versions, users and history; never overwrite originals.
6. Package Windows installer and macOS DMGs, sign/notarize where possible, and provide Linux source build instructions.
7. Gate tagged releases on offline installation and end-to-end editing/rendering tests on each platform.

The current Go entry point only opens a local development website. It does not provision or bundle the engine. Do not publish it as a finished Realms release.

## Development
From this directory run go build . and go test ./... . To open an independently configured local Rails instance, run the built executable with http://127.0.0.1:3000.
