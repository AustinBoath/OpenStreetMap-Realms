OpenStreetMap Realms 1.3.0
==========================
Create your own map worlds ("planets") on your own computer, draw them in a browser, and see them rendered live.
Everything is in this one folder: no Docker, no database setup, no terminal.

HOW TO USE
  1. Extract this whole folder anywhere (keep the files together).
  2. Double-click OpenStreetMap-Realms.exe.
  3. Click "New planet...", choose a name, type and administrator login (no email needed).
  4. Select the planet and click "Open" (or double-click it). Your browser shows the planet's map.
  5. Click "Edit with iD" to draw. Sign in with the planet login, draw, press Save. The map updates by itself.
  6. "Close" stops the planet. Your data is kept; open it again any time.

WHERE YOUR DATA LIVES
  %APPDATA%\OpenStreetMap Realms\planets\<planet>\   (database, settings, tile cache, backups)
  This is outside the program folder on purpose: updating or deleting the program never touches your planets.

WHAT WORKS IN THIS VERSION (1.3.0)
  - Planet types: Sandbox (endless land), Endless ocean (draw coastlines to make land) and Earth (real land, lakes, rivers,
    borders, country names and cities from Natural Earth - ready to edit, ~10 seconds to create)
  - Map tiles update right after every save (or once a minute - choose per planet in Manage > Planet settings)
  - Scale bar on the web map; the web map refreshes by itself when the planet changes
  - Create / open / close / restart / duplicate / rename / delete / reset, named backups and restore
  - Built-in map database with full edit history, OSM 0.6-compatible editing API, live tile rendering
  - Bundled iD editor, signed in through the planet's own login. JOSM works with Basic authentication (see "JOSM / API info")
  - Roles (admin, moderator, mapper, viewer), private / public / open access, optional self-registration
  - Planets are local to this computer (localhost only)

NOT YET IMPLEMENTED (so don't expect it)
  Random / Imported planet types, OSM XML import/export, multiple installed engine versions and in-app updates,
  Realms (remote hosting / sharing), a user-administration web page (use Manage > Users in the launcher),
  LAN access, the exact OpenStreetMap Carto style (tiles use a Carto-inspired Java renderer).

If the program does not start, look at %APPDATA%\OpenStreetMap Realms\launcher.log
Windows may warn that the exe is unsigned: choose "More info" > "Run anyway".

UPGRADING FROM 1.2.0
  Extract 1.3.0 anywhere and run it. Your planets are found automatically (they live in %APPDATA%). The first time a 1.2.0 planet is
  opened, 1.3.0 saves a backup named "before-engine-1-3-0" in that planet's backups folder, then opens it normally.
