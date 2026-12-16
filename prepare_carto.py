#!/usr/bin/env python3
"""Fetch official Carto sources, without substituting a custom style."""
import pathlib, subprocess
root=pathlib.Path(__file__).resolve().parent
dest=root/"carto-upstream"
if not dest.exists():
    subprocess.run(["git","clone","--depth","1","--branch","v5.9.0","https://github.com/openstreetmap-carto/openstreetmap-carto.git",str(dest)],check=True)
commit=subprocess.check_output(["git","rev-parse","HEAD"],cwd=dest,text=True).strip()
(dest/"UPSTREAM-COMMIT.txt").write_text(commit+"\n")
with (dest/"project.xml").open("w") as out:
    subprocess.run(["npx","--yes","--package=carto@1.2.0","carto","-a","3.0.22","project.mml"],cwd=dest,stdout=out,check=True)
print("Official OSM Carto compiled:",commit)

import shutil
shutil.copytree(root/"renderer",dest/"renderer",dirs_exist_ok=True)
if __import__('os').environ.get("GITHUB_ACTIONS")=="true":
    subprocess.run(["python3","renderer/smoke.py",str(dest)],check=True)
