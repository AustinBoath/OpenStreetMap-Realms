# OpenStreetMap Realms

**[AI Agent guide](AGENT.md)** · Exchange .osm files with ChatGPT Work Mode or automate local additions with Python.

**Your own OpenStreetMap server. On your desk. In one double-click.**

OpenStreetMap Realms turns a Windows PC into a private map world. Create planets, draw with the bundled iD editor, import real OpenStreetMap data, and watch tiles refresh live — no Docker, no cloud account, no terminal ritual.

Built by **[Austin Boath](https://github.com/AustinBoath)**.

---

## Why it exists

Most map stacks assume a team, a server, and a weekend of setup. Realms assumes you just want to *make something*.

- **Learn OSM tooling** without risking the live database  
- **Prototype cities, railways, or planning ideas** on a map you control  
- **Run classroom or workshop sessions** where every student has a full editor  
- **Build fictional worlds** (OpenGeoFiction-style backups, random countries, custom terrain)  
- **Import a real neighbourhood**, then redesign it locally  
- **Ship a themed experience** with a simple mod file

Everything stays on your machine. Planets live under `%APPDATA%\OpenStreetMap Realms\planets\` so updates never touch your data.

---

## Quick start

1. Download the latest **Setup** from [Releases](https://github.com/AustinBoath/OpenStreetMap-Realms/releases).
2. Run the installer once (unsigned dev builds — expect a SmartScreen prompt).
3. Launch **OpenStreetMap Realms**.
4. **New planet…** → pick a name, type, and admin login (no email).
5. Open the planet. Your browser shows the map.
6. **Edit with iD** → sign in with the planet login → draw → **Save**. Tiles update.

That is the whole loop.

---

## Planet types

| Type | What you get |
|------|----------------|
| **Sandbox** | Endless land. Draw anything. |
| **Endless ocean** | Blank sea — coastlines create land. |
| **Earth** | Real continents, lakes, rivers, borders and cities from Natural Earth, ready to edit in seconds. |
| **Concept** | Import live OpenStreetMap areas into a local copy (native API with automatic subdivision). |
| **Mod presets** | Country-shaped worlds contributed by mods. |

Import real geography when you need it. For large regions, prefer local `.osm` / regional extracts rather than hammering the public API.

---

## Built for makers

Realms is deliberately **mod-friendly**.

Drop a small JSON file (`.realmsmod`) and you can:

- Recolour the launcher  
- Add a **country preset** (area, latitude, terrain, seed)  
- Overlay GeoJSON — survey points, proposed lines, story markers  

No native code. No scripts. Declarative data only. Share a file; someone else imports it in two clicks.

```text
Mods → Import mod → enable → New planet → Mod · Your World
```

Starter: [`examples/sunrise-bay.realmsmod`](examples/sunrise-bay.realmsmod)  
Full format: **[MODDING.md](MODDING.md)**

We want people to fork the idea, theme it, and publish what they learn. The only hard rule: don’t ship anything malicious.

---

## What ships in the box

- Local **OSM 0.6-compatible** editing API (works with the bundled iD and with JOSM)
- Full history, changesets, roles (admin / moderator / mapper / viewer)
- Live raster tiles — including a **native offline OpenStreetMap Carto** path on Windows (Mapnik + PostGIS, no Docker)
- Concept-mode **import from OpenStreetMap** via the official map API, with automatic bbox subdivision
- Named backups, restore, duplicate, reset
- In-app updates from GitHub releases

Data you import from OpenStreetMap remains under the **ODbL**. Attribution is retained: © OpenStreetMap contributors.

---

## For contributors & tinkerers

```bash
git clone https://github.com/AustinBoath/OpenStreetMap-Realms.git
```

Java 21, Go, and a short `package.sh` / GitHub Actions path produce the Windows distribution. Architecture notes live in **[ARCHITECTURE.md](ARCHITECTURE.md)**. Concept imports and territory backups are documented in **[CONCEPT.md](CONCEPT.md)**.

Pull requests that improve stability, import reliability, modding, or the first-run experience are especially welcome.

---

## Credits

**OpenStreetMap Realms** is created and maintained by **Austin Boath**.

It stands on a lot of excellent open work:

- [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors (ODbL)
- [iD](https://github.com/openstreetmap/iD) editor
- Natural Earth (public domain)
- Mapnik, PostgreSQL, PostGIS, osm2pgsql
- H2, Eclipse Temurin, and the wider OSM tooling ecosystem

See **NOTICE.txt** for licences and versions.

---

## Licence & spirit

Use it. Break it. Mod it. Teach with it. Build a private atlas of the place you care about.

If Realms helps you ship a workshop, a fictional country, or a planning sketch that would have stayed in a notebook — that is the point.

Issues and ideas: [GitHub Issues](https://github.com/AustinBoath/OpenStreetMap-Realms/issues)  
Releases: [github.com/AustinBoath/OpenStreetMap-Realms/releases](https://github.com/AustinBoath/OpenStreetMap-Realms/releases)

---

<p align="center">
  <em>Map worlds of your own — by Austin Boath</em>
</p>
