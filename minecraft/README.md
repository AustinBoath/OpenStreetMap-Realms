# Minecraft world type · v1 preview

1. Use Minecraft Java 26.2, Java 25, Fabric Loader, Fabric API and JourneyMap. The companion was compiled against Loader 0.19.2, Fabric API 0.161.2+26.2 and JourneyMap 6.0.12. No Web Map server is required.
2. Choose New planet → Minecraft. Check the game folder, then click Install / update companion. For custom instances, select the folder containing mods. Restart Minecraft, enter the Overworld and give JourneyMap time to save. Follow multiplayer server rules.
3. Choose a detected world and click Test connection. A fresh signal should arrive within seconds. Select Link this world. The first time you view the map, a setup guide appears. Reopen it from the map or use Manage → Minecraft setup in the launcher to update the mod. Previously installed companions need version 1.1.0 for the live check.

If detection misses your world, browse to journeymap/data/sp or mp, then the world, overworld or DIM0, and day. A saved day map works offline. The mod writes a small local signal every 60 client ticks to realms-water/bridge.live. It expires after 15 seconds. No network port is opened by the mod. Keep the linked folder in place.

4. Switch between Carto, Satellite and Hybrid in the layer control. Hybrid blends Carto over imagery. In Edit, choose Trace JourneyMap or Carto in the iD Background panel. Draw a closed line, set boundary=administrative, admin_level=4 for a state or 8 for a town, and name it. Save to this local realm.

## Coverage and precision

The bridge reads only loaded Overworld chunks. It stores one immutable 256-byte survey per chunk next to day in realms-water. The desktop checks every 10 seconds in batches of 512. Old imagery works immediately. Revisit old areas with the mod for vector data. No world seed or server connection is required. Do not upload fictional data to public OSM.

X increases east, Z increases south, origin at 0°, 0°. One block spans one projected metre, with OSM coordinates rounded to 0.0000001°. Earth distances distort away from the equator. The preview supports the central ±20,037 km Web Mercator footprint. The imagery uses standard 512 × 512 day PNGs. It refreshes in the viewer as JourneyMap saves files.

Water follows the topmost block's fluid state. Biome tags identify rivers and ocean, other water defaults to lake. Coastline edges require known dry land on the other side. Water areas are divided at chunk boundaries. Trees, ice, bridges, tunnels and other cover can hide features. No data is inferred from blue pixels.

Dirt paths become gravel roads. Deepslate and cobbled deepslate become paved roads after 11 consecutive rows or columns. Strips can be 1–10 blocks wide. The centreline follows small shifts, including across chunks. One-block white concrete, wool, quartz or diorite markings between deepslate blocks count inside the road width. This is a heuristic. Long narrow roofs can qualify, and intersections, bends or covered sections may need manual correction. Inspect connections before routing.

Only first observations are imported to protect edits. For a fresh survey after terrain changes, close Minecraft and Realms, move realms-water aside, revisit the area and link a new planet. Existing planets retain their OSM data.

## Development

Run python minecraft/build.py with a Java 21 runtime to reproduce the mod. Dependencies are fetched and hash checked in minecraft/.cache. Mojang and JourneyMap binaries are not redistributed. Desktop builds embed only the bridge JAR. Run realms.MinecraftTest with H2 on the desktop classpath. The automated tests use generated fixtures, not a live Minecraft game.
