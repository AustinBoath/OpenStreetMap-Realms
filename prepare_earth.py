#!/usr/bin/env python3
"""Downloads the Natural Earth (public domain) shapefiles used by the Earth planet preset into data/earth/."""
import os, sys, urllib.request
B = "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/master"
LAYERS = ["50m_physical/ne_50m_land", "50m_physical/ne_50m_lakes", "50m_physical/ne_50m_rivers_lake_centerlines",
          "50m_cultural/ne_50m_admin_0_boundary_lines_land", "50m_cultural/ne_50m_admin_0_countries", "50m_cultural/ne_50m_populated_places_simple"]
out = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "data", "earth")
os.makedirs(out, exist_ok=True)
for l in LAYERS:
    for ext in ("shp", "dbf"):
        name = os.path.basename(l) + "." + ext
        dst = os.path.join(out, name)
        if os.path.exists(dst) and os.path.getsize(dst) > 0: continue
        urllib.request.urlretrieve(f"{B}/{l}.{ext}", dst)
        print("downloaded", name, os.path.getsize(dst))
open(os.path.join(out, "README.txt"), "w").write(
    "Natural Earth 1:50m vector data - https://www.naturalearthdata.com - public domain (no permission needed, credit appreciated).\n"
    "Used by the 'Earth' planet type to create a basic world: land (as natural=coastline), lakes, rivers, country borders, country and city names.\n")
print("data/earth ready")
