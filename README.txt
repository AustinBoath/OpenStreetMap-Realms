OpenStreetMap Realms 1.4.0
==========================
Create your own map worlds ("planets") on your own computer, draw them in a browser, and see them rendered live.
The map opens immediately with a local preview. The Windows app includes its own offline OpenStreetMap Carto renderer.

HOW TO USE
  1. Run OpenStreetMap-Realms-Setup.exe once. No separate database, Docker or WSL setup is required.
  2. Double-click OpenStreetMap-Realms.exe.
  3. Click "New planet...", choose a name, type and administrator login (no email needed).
  4. Select the planet and click "Open" (or double-click it). Your browser shows the planet's map.
  5. Click "Edit with iD" to draw. Sign in with the planet login, draw, press Save. The map updates by itself.
  6. "Close" stops the planet. Your data is kept; open it again any time.

WHERE YOUR DATA LIVES
  %APPDATA%\OpenStreetMap Realms\planets\<planet>\   (database, settings, tile cache, backups)
  This is outside the program folder on purpose: updating or deleting the program never touches your planets.

WHAT WORKS IN THIS VERSION (1.4.0)
  - Planet types: Sandbox (endless land), Endless ocean (draw coastlines to make land) and Earth (real land, lakes, rivers,
    borders, country names and cities from Natural Earth - ready to edit, ~10 seconds to create)
  - Map tiles update right after every save (or once a minute - choose per planet in Manage > Planet settings)
  - Scale bar on the web map; the web map refreshes by itself when the planet changes
  - Create / open / close / restart / duplicate / rename / delete / reset, named backups and restore
  - Built-in map database with full edit history, OSM 0.6-compatible editing API, live tile rendering
  - Bundled iD editor, signed in through the planet's own login. JOSM works with Basic authentication (see "JOSM / API info")
  - Roles (admin, moderator, mapper, viewer), private / public / open access, optional self-registration
  - Planets are local to this computer (localhost only)

UPDATES
  The launcher checks at startup. Click Update to build in the header to install in place.
  Updated! means the new build is installed. Open planets keep running. New code loads next launch.
  Initial Setup is unsigned. In-app updates verify the SHA-256 published by GitHub.

TERRITORY BACKUPS
  Choose New planet > OpenGeoFiction Backup / OpenStreetMap. Click the browser map.
  Pick an indexed administrative boundary and check the outline. Back up territory starts a local copy.
  Large sections split automatically. Public servers may rate-limit or refuse very large imports.
  Keep Realms open until completion. Failed downloads must be started again.
  The planet has an editable database, a compressed source.jsonl.gz with original metadata,
  and a named original-territory snapshot under Manage > Restore from backup.
  Copy that snapshot somewhere safe before deleting the local planet. No upload to the source occurs.
  Snapshots contain current map objects and dependencies, not historical versions or accounts.
  Cross-border dependencies can extend beyond the outline. Unclosed coastlines in extracts
  do not define a complete ocean, so territory extracts use a land background.

MAPS
  Mapnik renders the bundled OpenStreetMap Carto style using local PostGIS and osm2pgsql.
  The renderer runs offline from the first launch. Re-import after saves
  may take time for large planets. Check carto.log in the planet folder if rendering fails.

MODS
  Open Mods beside Check for updates. Choose Developers · Learn more for a working starter.
  Community mods are third-party creations. Back up planets and install from trusted sources.
  Imported mods start disabled. Enable one, then close the menu and reload any open map.

LOCAL OPENGEOFICTION WEBSITE
  Map in browser opens the packaged OpenGeofiction map view. The desktop adapter uses the
  upstream page templates, Bootstrap styles, Leaflet map class and zoom controls with the
  local Realms API, editor and accounts. It does not run the public Rails community services.
  Export saves the current view as OSM XML. Zoom in for large areas.
  While the local renderer starts, a labelled preview keeps the planet usable.
  The temporary PostGIS mirror is rebuilt from local map objects and removed on normal shutdown.
  Realms switches to Mapnik automatically when ready. The preview never enters the Carto cache.

WEBSITE BRANDING
  The map header shows the realm name by default. Manage > Website settings works while the planet runs.
  Upload a PNG or JPEG up to 5 MiB, check the preview and click OK. Refresh the map.
  Choose Use realm name to reset. Planet settings > Website opens the same editor.
  Logos are stored with the planet and included in local copies and backups.
