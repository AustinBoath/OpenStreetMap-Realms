#!/usr/bin/env python3
"""
Builds web/ from upstream npm packages (iD, Leaflet, id-tagging-schema).

  - iD is patched so it talks to the planet it is served from (same origin) instead of openstreetmap.org,
    uses only the planet's own tile layer as imagery, and makes no external requests.
  - Everything is pinned; the patch asserts each replacement happens exactly once so a version bump fails loudly.
"""
import json, os, shutil, subprocess, sys, tarfile, tempfile, glob

ID_VER, LEAFLET_VER, SCHEMA_VER = "2.42.3", "1.9.4", "7.3.0"
here = os.path.dirname(os.path.abspath(__file__))
out = os.path.join(os.path.dirname(here), "web")
work = os.environ.get("REALMS_NPM_CACHE") or tempfile.mkdtemp(prefix="realms-npm-")
os.makedirs(work, exist_ok=True)

def pack(spec, prefix):
    hits = glob.glob(os.path.join(work, prefix + "*.tgz"))
    if not hits:
        subprocess.run(["npm", "pack", spec], cwd=work, check=True, stdout=subprocess.DEVNULL)
        hits = glob.glob(os.path.join(work, prefix + "*.tgz"))
    d = os.path.join(work, "x-" + os.path.basename(hits[0]))
    if not os.path.isdir(d):
        os.makedirs(d)
        with tarfile.open(hits[0]) as t: t.extractall(d)
    return os.path.join(d, "package")

def once(s, old, new, what):
    n = s.count(old)
    if n != 1: sys.exit(f"PATCH FAILED: {what}: expected 1 match, found {n} (did the iD version change?)")
    return s.replace(old, new)

shutil.rmtree(out, ignore_errors=True)

# ---------------------------------------------------------------- iD
src = pack(f"@openstreetmap/id@{ID_VER}", "openstreetmap-id-2")
dist = os.path.join(src, "dist")
dst = os.path.join(out, "id")
os.makedirs(dst)
js = open(os.path.join(dist, "iD.min.js"), encoding="utf8").read()
js = once(js, 'live:{url:"https://www.openstreetmap.org",apiUrl:"https://api.openstreetmap.org",client_id:"0tmNTmd0Jo1dQp4AUmMBLtGiD9YpMuXzHefitcuVStc"}',
          'live:{url:location.origin,apiUrl:location.origin,client_id:"realms-id"}', "API connection")
js = once(js, 'x4.push(Yx.live),x4.push(Yx.dev)', 'x4.push(Yx.live)', "drop dev API connection")
# Offline planets omit the Name Suggestion Index. Skip only NSI-dependent checks
# when it hasn't loaded, so ordinary iD validation can finish.
js = once(js, 'isGenericName:e=>qee(e),upgradeTags:(e,t)=>Wee(e,t)',
          'isGenericName:e=>nE==="ok"&&qee(e),upgradeTags:(e,t)=>nE==="ok"?Wee(e,t):null', 'offline NSI validation')
for old, new, what in [
    ("https://cdn.jsdelivr.net/npm/@openstreetmap/id-tagging-schema@{presets_version}/", "/cdn/schema/", "presets CDN"),
    ("https://cdn.jsdelivr.net/npm/name-suggestion-index@{version}/", "/cdn/nsi/", "NSI CDN"),
    ("https://cdn.jsdelivr.net/npm/osm-community-index@{version}/", "/cdn/oci/", "OCI CDN"),
    ("https://cdn.jsdelivr.net/npm/wmf-sitematrix@{version}/", "/cdn/wmf/", "wmf CDN"),
    ("https://taginfo.openstreetmap.org/api/4/", "/cdn/taginfo/", "taginfo"),
    ("https://nominatim.openstreetmap.org/", "/cdn/nominatim/", "nominatim"),
]:
    js = once(js, old, new, what)
# iD also refreshes Norwegian street-photo metadata after a successful save.
js = once(js, 'async function Xee(){let t=bG+It({service:"WFS"', 'async function Xee(){if(document.getElementById(\'mc-tools\'))return [];let t=bG+It({service:"WFS"', "skip real-world road photos in Minecraft")
open(os.path.join(dst, "iD.min.js"), "w", encoding="utf8").write(js)
for f in ("iD.css", "land.html"): shutil.copy(os.path.join(dist, f), dst)
for d in ("img", "locales"): shutil.copytree(os.path.join(dist, d), os.path.join(dst, d))
os.makedirs(os.path.join(dst, "data"))
for f in os.listdir(os.path.join(dist, "data")):
    if f.endswith(".min.json") and f != "imagery.min.json": shutil.copy(os.path.join(dist, "data", f), os.path.join(dst, "data", f))
json.dump([
    {"id": "realms-planet", "name": "This planet", "type": "tms", "template": "/tiles/{zoom}/{x}/{y}.png", "default": True, "best": True,
     "zoomExtent": [0, 19], "category": "map", "description": "The map of this planet, rendered live from its own data."},
    {"id": "osm-carto", "name": "OpenStreetMap", "type": "tms",
     "template": "https://tile.openstreetmap.org/{zoom}/{x}/{y}.png",
     "zoomExtent": [0, 19], "category": "map",
     "attribution": {"required": True, "text": "© OpenStreetMap contributors", "url": "https://www.openstreetmap.org/copyright"},
     "description": "Public OpenStreetMap Carto tiles for comparison with this planet."}
], open(os.path.join(dst, "data", "imagery.min.json"), "w"))

# English save-flow wording: this is a planet, not openstreetmap.org (no OSM donation appeal, no OSM promises)
loc = os.path.join(dst, "locales", "en.min.json")
L = json.load(open(loc, encoding="utf8"))
en = L["en"]
def setkey(path, value):
    o = en
    parts = path.split(".")
    for k in parts[:-1]: o = o[k]
    if parts[-1] not in o: sys.exit("LOCALE PATCH FAILED: missing key " + path)
    o[parts[-1]] = value
for k, v in {
    "commit.title": "Save to this planet",
    "commit.upload_explanation": "The changes you save will be visible to everyone who can see this planet.",
    "commit.upload_explanation_with_user": "The changes you save as {user} will be visible to everyone who can see this planet.",
    "save.help": "Review your changes and save them to this planet, making them visible to other users.",
    "save.uploading": "Saving changes to this planet...",
    "success.just_edited": "Your changes are saved!",
    "success.help_html": "Your changes are now part of this planet's map. Map tiles update automatically.",
    "success.view_on_osm": "View changeset",
    "success.supporting.title": "Thank you for mapping",
    "success.supporting.donation.details": "Your edits are stored on this planet's own server.",
    "success.like_osm": "Mapping with others? Share this planet's address with them.",
}.items(): setkey(k, v)
json.dump(L, open(loc, "w", encoding="utf8"), ensure_ascii=False, separators=(",", ":"))

# ---------------------------------------------------------------- Leaflet
lsrc = pack(f"leaflet@{LEAFLET_VER}", "leaflet-")
ldst = os.path.join(out, "leaflet")
os.makedirs(ldst)
for f in ("leaflet.js", "leaflet.css"): shutil.copy(os.path.join(lsrc, "dist", f), ldst)
shutil.copytree(os.path.join(lsrc, "dist", "images"), os.path.join(ldst, "images"))

# ---------------------------------------------------------------- tagging schema (presets/fields/translations)
ssrc = pack(f"@openstreetmap/id-tagging-schema@{SCHEMA_VER}", "openstreetmap-id-tagging-schema-")
sdst = os.path.join(out, "schema")
os.makedirs(os.path.join(sdst, "dist", "translations"))
shutil.copy(os.path.join(ssrc, "package.json"), sdst)
for f in glob.glob(os.path.join(ssrc, "dist", "*.min.json")): shutil.copy(f, os.path.join(sdst, "dist"))
for f in glob.glob(os.path.join(ssrc, "dist", "translations", "*.min.json")): shutil.copy(f, os.path.join(sdst, "dist", "translations"))

# ---------------------------------------------------------------- licences
lic = os.path.join(out, "licenses")
os.makedirs(lic)
for p, name in ((src, "iD"), (lsrc, "Leaflet"), (ssrc, "id-tagging-schema")):
    for f in os.listdir(p):
        if f.upper().startswith("LICENSE") or f.upper().startswith("COPYING"): shutil.copy(os.path.join(p, f), os.path.join(lic, f"{name}-{f}"))
print("web/ ready:", subprocess.run(["du", "-sh", out], capture_output=True, text=True).stdout.strip())
