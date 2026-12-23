"""Rebuild the Fabric companion with Java 21 and Eclipse ECJ. Only original bridge classes are packaged."""
from pathlib import Path
import hashlib, json, subprocess, tempfile, urllib.request, zipfile, os, sys

here = Path(__file__).resolve().parent
deps = Path(sys.argv[1]) if len(sys.argv)>1 else here/'.cache'
deps.mkdir(exist_ok=True)
def fetch(name,url,digest):
    path=deps/name
    if not path.exists():
        urllib.request.urlretrieve(url,path)
    if hashlib.new('sha1' if len(digest)==40 else 'sha256',path.read_bytes()).hexdigest()!=digest:
        raise ValueError('Digest mismatch for '+name)
    return path

base='https://maven.fabricmc.net/net/fabricmc/'
ecj=fetch('ecj.jar','https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.43.0/ecj-3.43.0.jar','c786468c65e906498e7e36ece4e0d04c6d3dd34c9a61b34a3a5b512801911a82')
api=fetch('api.jar',base+'fabric-api/fabric-api/0.161.2+26.2/fabric-api-0.161.2+26.2.jar','4bedc5106b3d27aa77f55a2c496249279e8051ce206935a7e30dba2c9bac040f')
classpath=[
    fetch('fabric.jar',base+'fabric-loader/0.19.2/fabric-loader-0.19.2.jar','1b91025ac6b5253a49aabb22f658b5eed9fbba6dc88eb0e4a9364c7b2d1d1865'),
    fetch('jm.jar','https://cdn.modrinth.com/data/lfHFW1mp/versions/y8iq0Nus/journeymap-fabric-26.2-6.0.12.jar','2c93530f4806a1dcec1be5725c59e2865f44fdbc021543c157dfd260d0f48fb1')]
with zipfile.ZipFile(api) as z:
    for name in z.namelist():
        if name.endswith('.jar') and any(k in name for k in ('api-base','networking-api','lifecycle-events','fabric-rendering-v1')):
            target=deps/Path(name).name
            target.write_bytes(z.read(name))
            classpath.append(target)
sha='fee09fdb5a5345b3299abdf8c3bf3510ecbb145a'
v=json.loads(fetch('ver',f'https://piston-meta.mojang.com/v1/packages/{sha}/26.2.json',sha).read_bytes())
game=v['downloads']['client']
classpath.append(fetch('mc.jar',game['url'],game['sha1']))
for lib in v['libraries']:
    item=lib['downloads']['artifact']
    if any(k in item['path'] for k in ('brigadier','datafixerupper','authlib','jspecify','joml','guava/guava','fastutil','slf4j-api')):
        classpath.append(fetch(Path(item['path']).name,item['url'],item['sha1']))
with tempfile.TemporaryDirectory() as dest:
    subprocess.run(['java','-jar',str(ecj),'-21','-proc:none','-cp',os.pathsep.join(map(str,classpath)),
                    '-d',dest,str(here/'RealmsBridge.java'),str(here.parent/'LocationIndex.java')],check=True)
    with zipfile.ZipFile(here/'Realms-Bridge-26.2.jar','w') as z:
        for path,name in [(here/'fabric.mod.json','fabric.mod.json')]+[(p,p.relative_to(dest).as_posix()) for p in sorted(Path(dest).rglob('*.class'))]:
            z.writestr(zipfile.ZipInfo(name,(2026,1,1,0,0,0)),path.read_bytes(),zipfile.ZIP_DEFLATED)
