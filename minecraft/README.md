# Minecraft world type · v1 preview

1. Use Minecraft Java 26.2, Java 25, Fabric Loader, Fabric API and JourneyMap. The companion was compiled against Loader 0.19.2, Fabric API 0.161.2+26.2 and JourneyMap 6.0.12. No Web Map server is required.
2. Choose New planet → Minecraft. Check the game folder, then click Install / update companion. For custom instances, select the folder containing mods. Restart Minecraft, enter the Overworld and give JourneyMap time to save. Follow multiplayer server rules.
3. Choose a detected world and click Test connection. A fresh signal should arrive within seconds. Select Link this world. The first time you view the map, a setup guide appears. Reopen it from the map or use Manage → Minecraft setup in the launcher to update the mod. Linked planets check for bridge 1.4.0 before starting the map server. Realms installs the bundled bridge if missing and backs up an outdated JAR in mods as a .bak before replacing it. If Minecraft locks the JAR, fully close the game and choose Check again. After installation, relaunch Minecraft with Fabric, enter this Overworld and select Check again. The first launch after an automatic update requires a fresh signal from the updated bridge. Subsequent launches with the current mod can use saved imagery offline.

Only the Realms companion is updated. Realms leaves Minecraft, Fabric, JourneyMap and other mods untouched. Resolve duplicate bridges or a newer unsupported version manually. Keep linked worlds under the instance’s journeymap/data directory. Saved-world-only planets without a JourneyMap link skip the bridge check.

If detection misses your world, browse to journeymap/data/sp or mp, then the world, overworld or DIM0, and day. A saved day map works offline. The mod writes a small local signal every 60 client ticks to realms-water/bridge.live. It expires after 15 seconds. No network port is opened by the mod. Keep the linked folder in place.

4. Switch between Carto, Satellite and Hybrid in the layer control. Hybrid blends Carto over imagery. In Edit, use the same three choices in iD’s Backgrounds panel or toolbar. Draw a closed line, set boundary=administrative, admin_level=4 for a state or 8 for a town, and name it. Save to this local realm.

## Location HUD · Bridge 1.4.0

The upper-left HUD uses Minecraft’s font at 80% scale. Enter a linked Overworld and open its planet in Realms to sync. After saving edits, allow about 15 seconds. The bridge reads a world-specific copy of named boundaries in realms-water/places-v1.bin. It works offline after syncing. No player positions are sent to Realms.

Use named closed administrative ways or boundary/multipolygon relations with admin_level=8 (town), 4 (state) or 2 (country). Named place areas also work. The most local matching area wins within each tier. Missing levels are omitted. If no town contains the player, a nearby place marker can supply a name within 1,024 blocks for cities, 512 for towns, 256 for villages or 128 for hamlets. A mapped town outline takes precedence over a same-name marker. A marker is an approximation. Use boundaries for precise transitions.

## Scan a Java save without visiting chunks

Choose **Manage → Scan saved Minecraft world** on a Minecraft planet, or **New planet → Minecraft - scan a saved world (offline)**. Close the world first or use a consistent backup of your server. Select the world folder. Use the same folder for later scans of this planet. The scanner reads saved Overworld regions locally. It never writes to the save, generates unexplored terrain or downloads remote server chunks.

Leave **Scan all saved chunks** selected for all fully generated chunks. Untick it to enter centre X/Z and width/height. For example, 5,000 × 5,000 centred on 0,0 covers X and Z from −2,500 through 2,499. The scanner reads intersecting chunks. An ocean mask clips all three backgrounds to the exact rectangle. Existing vectors and the edges of intersecting chunks can still appear as editable features in iD. Scan all to remove the mask. Stopping keeps imported batches. Repeat to fill gaps.

Satellite uses JourneyMap imagery where available, with a simple colour per surface block underneath. Scan again to refresh this fallback. Scans use full Java chunks with modern block palettes and gzip, zlib, raw or LZ4 compression. LZ4 support uses at.yawk.lz4:lz4-java:1.10.1 (Apache 2.0, licence bundled in the desktop JAR).

## Coverage and precision

The bridge reads only loaded Overworld chunks. It stores one immutable 256-byte survey per chunk next to day in realms-water. The desktop checks every 10 seconds in batches of 512. Old imagery works immediately. Revisit old areas or scan a saved world for vector data. No world seed or server connection is required. Do not upload fictional data to public OSM.

X increases east, Z increases south, origin at 0°, 0°. One block spans one projected metre, with OSM coordinates rounded to 0.0000001°. Earth distances distort away from the equator. The preview supports the central ±20,037 km Web Mercator footprint. The imagery uses standard 512 × 512 day PNGs. It refreshes in the viewer as JourneyMap saves files.

Water follows the topmost block's fluid state. Biome tags identify rivers and ocean, other water defaults to lake. Coastline edges require known dry land on the other side. Water areas are divided at chunk boundaries. Trees, ice, bridges, tunnels and other cover can hide features. No data is inferred from blue pixels.

Dirt paths become gravel roads. Deepslate, cobbled deepslate and cobbled, polished, tile or brick deepslate slabs become paved roads after 11 consecutive rows or columns. Strips can be 1–10 blocks wide. The centreline follows small shifts, including across chunks. One-block white concrete, wool, quartz or diorite markings between deepslate blocks count inside the road width. This is a heuristic. Long narrow roofs can qualify, and intersections, bends or covered sections may need manual correction. Inspect connections before routing.

First observations protect edits. A rescan or a new bridge visit can fill missing paved road cells. The bridge stores a one-time supplement under realms-water/ramps for older surveys. For a fresh survey after terrain changes, close Minecraft and Realms, move realms-water aside, revisit the area and link a new planet. Existing planets retain their OSM data.

## Development

Run python minecraft/build.py with a Java 21 runtime to reproduce the mod. Dependencies are fetched and hash checked in minecraft/.cache. Mojang and JourneyMap binaries are not redistributed. Run realms.MinecraftTest with H2 and lz4-java 1.10.1 on the desktop classpath. The automated tests use generated fixtures, not a live Minecraft game.

## Recover a map after a scan

If Realms reports “File corrupted while reading record” for geo.mv.db, leave the original planet stopped. Select it and choose **Manage → Recover Minecraft map**. Allow free space for two database copies and the survey images. Recovery works on a copy. It tries the latest database first, including rebuilding reachable data when the H2 2.2.220 page counts disagree. It can also try up to five saved database versions. If successful, open **Recovered [planet name]** and check the roads, water and your recent edits. The original folder remains in place.

Older versions may lack recent edits. If no usable copy is available, keep the original folder. Try a known good backup on a duplicate or create a new offline planet from the Minecraft save. Rescanning does not reproduce hand-drawn iD edits.

The desktop now saves a snapshot before a saved-world scan and reopens the database to read the map tables afterwards. Backups and reduced compaction require additional disk space.
