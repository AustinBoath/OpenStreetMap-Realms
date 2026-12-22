"""Build one portable HTML from an additions-only OSM file."""
import argparse, json, re
from pathlib import Path
import xml.etree.ElementTree as ET

def read(path, proposal):
    data=path.read_bytes()
    if len(data) > (5000000 if proposal else 80000000) or b'<!DOCTYPE' in data.upper() or b'<!ENTITY' in data.upper() or b'\0' in data:
        raise ValueError("Unsafe or oversized XML")
    root=ET.fromstring(data.decode('utf-8'))
    if root.tag!='osm' or root.get('version')!='0.6':
        raise ValueError('Expected OSM 0.6')
    ids={'node':set(),'way':set()}
    clean=ET.Element('osm',version='0.6')
    for el in root:
        if el.tag=='bounds' and not proposal: continue
        if not proposal and el.tag not in ids: continue
        if el.tag not in ids or el.get('action') or el.get('visible')=='false':
            raise ValueError('Expected new nodes and ways only')
        i=el.attrib['id']
        if i in ids[el.tag] or not re.fullmatch('-[1-9][0-9]{0,14}' if proposal else '-?[1-9][0-9]*',i):
            raise ValueError('Duplicate or invalid ID '+i)
        ids[el.tag].add(i)
        out=ET.SubElement(clean,el.tag,id=i)
        if el.tag=='node':
            for k,m in [('lat',85.05112878),('lon',180)]:
                v=float(el.attrib[k])
                if not -m<=v<=m: raise ValueError('Outside Web Mercator')
                out.set(k,str(v))
        keys=set()
        for child in el:
            if proposal and len(child): raise ValueError('Nested XML')
            if child.tag=='nd' and el.tag=='way':
                ET.SubElement(out,'nd',ref=child.attrib['ref'])
            elif child.tag=='tag':
                k=child.attrib['k']
                if proposal and (not k or k in keys): raise ValueError('Invalid tag key')
                keys.add(k)
                if proposal or k in ('name','highway','natural','building','landuse','leisure','railway','amenity','waterway','man_made'):
                    ET.SubElement(out,'tag',k=k,v=child.attrib['v'])
            elif proposal: raise ValueError('Unsupported XML')
    if proposal and len(root)>10000: raise ValueError('Over 10000 objects')
    if not ids['node']: raise ValueError('Empty map')
    for way in clean.findall('way'):
        refs=[x.get('ref') for x in way.findall('nd')]
        if (proposal and len(refs)>2000) or len(set(refs))<2 or not set(refs)<=ids['node']:
            if proposal: raise ValueError('Incomplete way '+way.get('id'))
            clean.remove(way)
    return data.decode('utf-8') if proposal else ET.tostring(clean,encoding='unicode')

def main():
    a=argparse.ArgumentParser()
    a.add_argument('proposal',type=Path)
    a.add_argument('output',type=Path)
    a.add_argument('--title',default='Realm proposal')
    a.add_argument('--context',type=Path)
    a.add_argument('--satellite',type=Path)
    a.add_argument('--credit',default='')
    a.add_argument('--source',default='Local context')
    p=a.parse_args()
    if p.output.suffix.lower()!='.html': a.error('Choose an HTML output')
    images=[]
    if p.satellite:
        if not p.credit: a.error('Supply imagery credit')
        images=json.loads(p.satellite.read_text())
        for ((s,w),(n,e)),url in images:
            if not (-86<s<n<86 and -180<=w<e<=180 and re.fullmatch('data:image/(jpeg|png);base64,[A-Za-z0-9+/=]+',url)): raise ValueError('Invalid image')
    payload=dict(title=p.title,xml=read(p.proposal,True),context=read(p.context,False) if p.context else '',images=images,credit=p.credit,source=p.source)
    def asset(name):return (Path(__file__).resolve().parents[1]/'assets'/name).read_text(encoding='utf-8')
    html=asset('viewer.html').replace('/*CSS*/',asset('leaflet.css')).replace('/*JS*/','/*'+asset('LICENSE.txt')+'*/\n'+asset('leaflet.js').split('//# sourceMappingURL')[0]).replace('/*DATA*/',json.dumps(payload,ensure_ascii=True).replace('<',r'\u003c'))
    p.output.write_text(html,encoding='utf-8')
    print(p.output,len(html),'characters')
if __name__=='__main__':main()
