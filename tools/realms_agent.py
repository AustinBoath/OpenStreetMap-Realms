#!/usr/bin/env python3
"""Local Realms agent CLI. Python 3.9+, standard library only."""
import argparse, os, urllib.request, urllib.parse, base64, sys, xml.etree.ElementTree as ET, ipaddress
def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--url',required=True,help='Running local realm URL')
    s=p.add_subparsers(dest='cmd',required=True)
    e=s.add_parser('export'); e.add_argument('bbox',help='west,south,east,north'); e.add_argument('output')
    a=s.add_parser('prepare'); a.add_argument('input'); a.add_argument('output')
    u=s.add_parser('apply'); u.add_argument('input'); u.add_argument('--yes',action='store_true')
    args=p.parse_args()
    url=urllib.parse.urlsplit(args.url)
    if url.scheme!='http' or url.hostname not in ('localhost','127.0.0.1','::1') or url.username or url.password or url.query or url.fragment or url.path not in ('','/'):
        p.error('Use the local realm HTTP origin only')
    base=args.url.rstrip('/')+'/api/0.6'
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self,*a,**kw): return None
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),NoRedirect())
    def request(path,method='GET',data=None):
        headers={'Content-Type':'text/xml'}
        token=os.environ.get('REALMS_TOKEN')
        if token: headers['Authorization']='Bearer '+token
        elif os.environ.get('REALMS_USER') and os.environ.get('REALMS_PASSWORD'):
            headers['Authorization']='Basic '+base64.b64encode((os.environ['REALMS_USER']+':'+os.environ['REALMS_PASSWORD']).encode()).decode()
        with opener.open(urllib.request.Request(base+path,data=data,headers=headers,method=method),timeout=60) as r: return r.read()
    def read(path):
        with open(path,'rb') as f: data=f.read(20_000_001)
        if len(data)>20_000_000 or b'<!DOCTYPE' in data.upper() or b'<!ENTITY' in data.upper(): raise ValueError('Unsafe or oversized XML')
        return ET.fromstring(data)
    def validate(root):
        if root.tag!='osmChange' or len(root)!=1 or root[0].tag!='create': raise ValueError('Only create-only osmChange files are accepted')
        ids={k:set() for k in ('node','way','relation')}
        for el in root[0]:
            if el.tag not in ids: raise ValueError('Unknown element')
            n=int(el.attrib['id'])
            if n>=0 or n in ids[el.tag]: raise ValueError('IDs must be unique negative integers per type')
            ids[el.tag].add(n)
            if el.tag=='node' and not (-90<=float(el.attrib['lat'])<=90 and -180<=float(el.attrib['lon'])<=180): raise ValueError('Invalid coordinates')
        for el in root[0]:
            for child in el:
                if child.tag=='nd' and int(child.attrib['ref']) not in ids['node']: raise ValueError('Missing local node')
                if child.tag=='member' and int(child.attrib['ref']) not in ids[child.attrib['type']]: raise ValueError('Missing local member')
        return {k:len(v) for k,v in ids.items()}
    if args.cmd=='export':
        w,s,e,n=map(float,args.bbox.split(','))
        if not (-180<=w<e<=180 and -90<=s<n<=90): raise ValueError('Invalid bbox')
        data=request('/map?'+urllib.parse.urlencode({'bbox':args.bbox}))
        with open(args.output,'wb') as f:f.write(data)
    elif args.cmd=='prepare':
        src=read(args.input)
        if src.tag!='osm': raise ValueError('Expected osm root')
        root=ET.Element('osmChange',version='0.6',generator='Realms Agent CLI')
        create=ET.SubElement(root,'create')
        for el in src:
            if el.tag in ('node','way','relation'):
                for key in ('version','changeset','timestamp','uid','user','visible'): el.attrib.pop(key,None)
                create.append(el)
        print(validate(root))
        ET.ElementTree(root).write(args.output,encoding='utf-8',xml_declaration=True)
    else:
        root=read(args.input); print(validate(root))
        if not args.yes: p.error('Review the file, then pass --yes to apply')
        cid=int(request('/changeset/create','PUT',b'<osm><changeset><tag k="comment" v="AI agent import"/></changeset></osm>'))
        try:
            for el in root[0]: el.set('changeset',str(cid))
            result=request('/changeset/%d/upload'%cid,'POST',ET.tostring(root,encoding='utf-8'))
            print(result.decode())
        finally:
            request('/changeset/%d/close'%cid,'PUT',b'')
if __name__=='__main__':
    try: main()
    except Exception as exc: sys.exit(str(exc))
