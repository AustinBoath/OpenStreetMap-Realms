import pathlib,subprocess,sys,struct
root=pathlib.Path(sys.argv[1]).resolve()
xml=b"""<osm version="0.6">
<node id="1" lat="0" lon="0"/>
<node id="2" lat="0" lon="1"/>
<node id="3" lat="1" lon="1"/>
<node id="4" lat="1" lon="0"/>
<node id="5" lat="0.001" lon="0.0001"/>
<node id="6" lat="0.001" lon="0.01"/>
<way id="7"><nd ref="1"/><nd ref="2"/><nd ref="3"/><nd ref="4"/><nd ref="1"/><tag k="natural" v="coastline"/></way>
<way id="8"><nd ref="5"/><nd ref="6"/><tag k="highway" v="motorway"/><tag k="name" v="Test"/></way>
</osm>
"""
subprocess.run(['docker','build','-t','realms-carto:5.9.0-r1',str(root/'renderer')],check=True)
data=subprocess.check_output(['docker','run','--rm','-i','--network=none','-v',str(root)+':/style:ro','realms-carto:5.9.0-r1'],
    input=b'load 1\n'+xml+b'17 65536 65535\n17 65535 65535\n17 65544 65528\nload 1\n'+xml.replace(b'motorway',b'residential')+b'17 65536 65535\n')
import io
stream=io.BytesIO(data)
def png():
    result=stream.read(int(stream.readline()))
    assert result.startswith(b'\x89PNG') and struct.unpack('>II',result[16:24])==(256,256)
    return result
assert stream.readline()==b'ready\n'
road=png()
sea=png()
assert road!=sea and png()!=sea
assert stream.readline()==b'ready\n'
assert road!=png()
