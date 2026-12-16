"""One private PostGIS cluster per running planet. No network listener."""
import sys, subprocess, os, tempfile
import mapnik

def run(*args, sql=None):
    subprocess.run(args, input=sql, text=True, stdout=sys.stderr, check=True)

def query(sql):
    run('psql','-X','-v','ON_ERROR_STOP=1','gis',sql=sql)

def initialise():
    root=tempfile.mkdtemp()
    run('initdb','-D',root,'--no-sync','--auth=trust')
    run('pg_ctl','-D',root,'-l',root+'/log','-o',"-F -c listen_addresses='' -c jit=off",'-w','start')
    run('createdb','gis')
    query('CREATE EXTENSION postgis; CREATE EXTENSION hstore;')
    run('psql','-v','ON_ERROR_STOP=1','-d','gis','-f','functions.sql')
    query("""
    CREATE TABLE icesheet_polygons(way geometry(Geometry,3857));
    CREATE TABLE icesheet_outlines(way geometry(Geometry,3857), ice_edge text);
    CREATE TABLE ne_110m_admin_0_boundary_lines_land(way geometry(Geometry,3857));
    CREATE TABLE water_polygons(way geometry(Geometry,3857));
    CREATE INDEX ON water_polygons USING gist(way);
    CREATE VIEW simplified_water_polygons AS SELECT way FROM water_polygons;
    """)

def load(ocean):
    with open('/tmp/world.osm','wb') as out:
        for line in sys.stdin.buffer:
            out.write(line)
            if line.strip()==b'</osm>':
                break
        else:
            raise EOFError()
    run('osm2pgsql','--create','-G','--hstore','--style','openstreetmap-carto.style',
        '--tag-transform-script','openstreetmap-carto.lua','-C','128','-d','gis','/tmp/world.osm')
    os.unlink('/tmp/world.osm')
    query('TRUNCATE water_polygons;')
    if ocean:
        # Both closed ways and coastlines split at OSM's node limit.
        query("""
        WITH edges AS (
          SELECT way FROM planet_osm_line WHERE "natural"='coastline'
          UNION ALL SELECT ST_Boundary(way) FROM planet_osm_polygon WHERE "natural"='coastline'
        ), land AS (SELECT ST_BuildArea(ST_Node(ST_Collect(way))) AS geom FROM edges)
        INSERT INTO water_polygons
        SELECT ST_Subdivide(ST_Difference(ST_MakeEnvelope(-20037508.35,-20037508.35,
          20037508.35,20037508.35,3857), COALESCE(geom,ST_GeomFromText('POLYGON EMPTY',3857))),512)
        FROM land;
        """)
    m=mapnik.Map(256,256)
    mapnik.load_map(m,'/style/project.xml',False)
    m.buffer_size=128
    return m

def tile(m,z,x,y):
    half=20037508.342789244
    width=2*half/(1<<z)
    left=x*width-half
    top=half-y*width
    m.zoom_to_box(mapnik.Box2d(left,top-width,left+width,top))
    image=mapnik.Image(256,256)
    mapnik.render(m,image)
    return image.tostring('png')

initialise()
for line in sys.stdin.buffer:
    cmd=line.split()
    if cmd[0]==b'load':
        style=load(cmd[1]==b'1')
        print('ready')
    else:
        data=tile(style,*map(int,cmd))
        print(len(data))
        sys.stdout.buffer.write(data)
