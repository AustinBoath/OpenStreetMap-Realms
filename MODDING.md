# Welcome, developers!

Make Realms the setup **you** want. Try a new palette, share a country you generated, or draw a proposed railway over your map. Tinker, experiment and share what you learn. All we ask is that you don’t ship anything malicious.

## Your first mod

1. Save [Sunrise Bay](examples/sunrise-bay.realmsmod) or use **Mods → Developers · Learn more → Save starter mod**.
2. Open the file in a text editor. Change the author, name and ID. Keep the quotes around the version.
3. Select **Mods → Import mod**, review the details and enable it. Close the menu to apply the theme.
4. Choose **New planet → Mod · Sunrise Bay**. Open the map and hover over the survey point. Toggle the overlay with the layer control.
5. Reimport your edited file to replace the same ID. Enable it again and refresh the map. A changed country preset applies to new worlds only.

## Format 1

Use one UTF-8 JSON file with a .realmsmod or .json extension. A ZIP containing only mod.json at its root also works. The compressed and unpacked limits are both 4 MiB. The importer accepts declarative data only. It does not load native libraries, JavaScript, JARs or executables.

| Field | Meaning |
| --- | --- |
| format | Required integer 1 |
| id | Required unique identifier, 1–48 lowercase letters, digits or hyphens, starting with a letter or digit |
| name, author, version | Required strings, up to 80 characters each |
| description | Optional short text up to 500 characters |
| header | Launcher colour in #RRGGBB format. Use a dark colour for contrast. The first enabled ID in alphabetical order wins. |
| country | Preset object with integer area in km² (10–268000), latitude (−65 to 65), terrain (0 mixed, 1 lowlands, 2 mountains, 3 rugged coast), and signed 64-bit integer seed |
| overlay | GeoJSON FeatureCollection in longitude, latitude order. Use Point, LineString, Polygon or their Multi variants. A feature’s properties.name sets its tooltip. |
| color | Overlay colour in #RRGGBB format |
| planet | Optional planet folder ID. Without it, every local planet shows the overlay. |

Include at least one of header, country and overlay. Avoid angle brackets and control characters in display text. Overlays are visible to anyone with map access and do not change saved OSM objects. Leave private data out of shared packages.

## Testing changes to the importer

Run the realms.ModsTest class with the compiled application and H2 on the Java 21 classpath. It uses a temporary home and checks world creation, layer visibility and malformed packages.
