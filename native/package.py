"""Collect relocatable x64 dependencies. Downloads occur only on the build runner."""
import hashlib, pathlib, subprocess, shutil, sys, zipfile, os, concurrent.futures
from pathlib import Path
dest=Path(sys.argv[1]).resolve()/'native'
downloads=Path(os.getenv('RUNNER_TEMP','/tmp'))/'realms-deps'
downloads.mkdir(exist_ok=True)
sources={
    'postgres': ('https://get.enterprisedb.com/postgresql/postgresql-16.16-4-windows-x64-binaries.zip','0e826c1a89861d42ebd2cbbb39a98a6ee500e5a4777851b28649351813a9dd96'),
    'postgis': ('https://download.osgeo.org/postgis/windows/pg16/postgis-bundle-pg16-3.7.0x64.zip','d7e6f505f44e8ae1668a87b79104713fe39fe8ef3dbb4cee5ece9b32874a654a'),
    'osm': ('https://osm2pgsql.org/download/windows/osm2pgsql-1.11.0-x64.zip','4c739990f0be76e30b8290c54e0e517b7972d46407b47f24418438bce0cf9349')
}
def download(key):
    url,digest=sources[key]
    archive=downloads/(key+'.zip')
    if not archive.exists():
        subprocess.run(['curl','-fsSL','--retry','3','--max-time','600',url,'-o',str(archive)],check=True)
    with archive.open('rb') as f:
        actual=hashlib.file_digest(f,'sha256').hexdigest()
    if digest!=actual:raise ValueError(f'{key} checksum mismatch {actual}')
with concurrent.futures.ThreadPoolExecutor(3) as pool:
    list(pool.map(download,sources))
def keep(pkg,path):
    if pkg=='osm':return '/' not in path
    if pkg=='postgres':
        if path.startswith('bin/'):
            return (path.endswith('.dll') and not path.startswith('bin/wx')) or path[4:] in ('postgres.exe','initdb.exe','pg_ctl.exe','psql.exe','createdb.exe')
        return path.startswith(('share/','lib/hstore.dll','lib/plpgsql.dll','lib/dict_snowball.dll','lib/utf8','lib/latin','lib/cyrillic','lib/euc','lib/ascii','lib/pgoutput.dll')) or path.endswith('license.txt') or path.endswith('licenses.txt')
    if path.startswith('bin/'):
        return path.endswith('.dll') and not path.startswith(('bin/libgdal','bin/libSFCGAL','bin/libgsl','bin/libarchive','bin/libfreexl'))
    return path in ('lib/postgis-3.dll','share/extension/postgis.control','share/extension/postgis--3.7.0.sql','LICENSE','README.txt') or path.endswith('/proj/proj.db')
for pkg in sources:
    with zipfile.ZipFile(downloads/(pkg+'.zip')) as z:
        for e in z.infolist():
            path=e.filename.partition('/')[2]
            if e.is_dir() or not keep(pkg,path):continue
            target=dest/('osm' if pkg=='osm' else 'pg')/path
            if target.exists():continue
            target.parent.mkdir(parents=True,exist_ok=True)
            with z.open(e) as f,target.open('wb') as out:shutil.copyfileobj(f,out)

if len(sys.argv)>2:
    sdk=Path(sys.argv[2])
    m=dest/'mapnik'
    m.mkdir(exist_ok=True)
    for f in (sdk/'bin').rglob('*'):
        if f.is_file() and f.suffix.lower() in ('.dll','.input'):
            shutil.copy2(f,m/f.name)
    for f in (sdk/'share').rglob('copyright'):
        to=dest/'licenses'/f.parent.name/'copyright'
        to.parent.mkdir(parents=True,exist_ok=True)
        shutil.copy2(f,to)
    shutil.copy2(next((sdk/'share').rglob('proj.db')),m/'proj.db')
    shutil.copy2('build-native/Release/realms-mapnik.exe',m)
    if not list(m.glob('*postgis*.input')):
        print('Checking statically linked PostGIS during render test')
    vs=Path(os.environ['ProgramFiles(x86)'])/'Microsoft Visual Studio/Installer/vswhere.exe'
    found=subprocess.check_output([str(vs),'-latest','-products','*','-property','installationPath'],text=True).strip()
    runtime=sorted((Path(found)/'VC/Redist/MSVC').glob('*/x64/Microsoft.VC*.CRT'))[-1]
    for folder in (m,dest/'pg/bin',dest/'osm'):
        for lib in runtime.glob('*.dll'):shutil.copy2(lib,folder)
print('Bundled native files:',sum(p.stat().st_size for p in dest.rglob('*') if p.is_file()))
