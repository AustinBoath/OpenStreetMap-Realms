"""Compile the pinned OpenGeofiction Rails map view for local Realms routes."""
from pathlib import Path
import re, shutil, subprocess, sys, tempfile

REV='547ff61efcbf8c0b72acd6165eeeb289ad91f099'
URL='https://github.com/geofictician/opengeofiction-website'
tmp=Path(tempfile.mkdtemp())
if len(sys.argv)>1:
    src,tools,dest=map(Path,sys.argv[1:])
else:
    src,tools,dest=tmp/'upstream',tmp/'tools',Path('web/ogf')
    subprocess.run(['git','init','-q',str(src)],check=True)
    subprocess.run(['git','fetch','--depth=1',URL+'.git',REV],cwd=src,check=True)
    subprocess.run(['git','checkout','-q','FETCH_HEAD'],cwd=src,check=True)
    subprocess.run(['npm','install','--prefix',str(tools),'--ignore-scripts','--no-fund','--no-audit','sass@1.77.8','bootstrap@4.5.3','ngraph.path@1.5.0','ngraph.graph@20.1.2','esbuild@0.25.5'],check=True)
if subprocess.check_output(['git','rev-parse','HEAD'],cwd=src,text=True).strip()!=REV:
    raise ValueError('Unexpected OpenGeofiction revision')
dest.mkdir(parents=True,exist_ok=True)
assets=src/'app/assets'
views=src/'app/views/layouts'
mods=tools/'node_modules'
for f in ('explore.js','explore.css','agent.js'):
    shutil.copy(f,dest/f)
for dep in ('ngraph.path','ngraph.graph','ngraph.events'):
    shutil.copy(mods/dep/'LICENSE',dest/(dep+'-LICENSE.txt'))
shutil.copy('routing.js',tools/'routing.js')
subprocess.run([str(mods/'.bin/esbuild'),str(tools/'routing.js'),'--bundle','--outfile='+str(dest/'router.js')],check=True)
subprocess.run(['node','route_test.cjs',str((dest/'router.js').resolve())],check=True)
shutil.copy(src/'LICENSE',dest/'LICENSE.txt')
shutil.copy(mods/'bootstrap/LICENSE',dest/'bootstrap-license.txt')
(dest/'source.txt').write_text(URL+'/tree/'+REV+'\nLocal map view adapted by OpenStreetMap Realms. See prepare_ogf.py in the Realms source.\n')
scss=(assets/'stylesheets/common.scss').read_text().replace('@import "rails_bootstrap_forms";','')
scss='@function image-url($name){ @return url("/static/ogf/images/#{$name}"); }\n'+scss
(tmp/'screen.scss').write_text(scss)
subprocess.run([str(mods/'.bin/sass'),'--quiet','--no-source-map','--style=compressed',
    '-I',str(assets/'stylesheets'),'-I',str(mods/'bootstrap/scss'),str(tmp/'screen.scss'),str(dest/'screen.css')],check=True)
for name in set(re.findall(r'/static/ogf/images/([\w./-]+)',(dest/'screen.css').read_text()))|{'osm_logo.svg','osm_logo.png','searching.gif'}:
    original=assets/'images'/name
    if original.is_file():
        target=dest/'images'/name
        target.parent.mkdir(parents=True,exist_ok=True)
        shutil.copy(original,target)

# Keep the upstream map class and layer selection. Local planet is default; OpenStreetMap Carto is available for comparison.
js=(assets/'javascripts/leaflet.map.js').read_text()
js=js[:js.index('    var copyright')] + '''
    this.baseLayers = [
      L.tileLayer('/tiles/{z}/{x}/{y}.png', {
        name:'This planet',code:'B',keyid:'ogf-carto',maxZoom:19,maxNativeZoom:19,updateWhenIdle:true,updateWhenZooming:false,keepBuffer:3,
        attribution:document.getElementById('credits').innerHTML
      }),
      L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
        name:'OpenStreetMap',code:'O',keyid:'osm-carto',maxZoom:19,maxNativeZoom:19,
        attribution:'&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a> contributors'
      })
    ];
''' + js[js.index('    this.on("layeradd"'):]
js=js[:js.index('  getUrl: function')]+'});\n'
(dest/'map.js').write_text('L.OSM={};var I18n={t:k=>k.endsWith(".in")?"Zoom in":"Zoom out"};\n'+js)
shutil.copy(assets/'javascripts/leaflet.zoom.js',dest/'zoom.js')

def view(name):return (views/(name+'.html.erb')).read_text()
site=view('site').split('<% if defined?')[0]
site=site.replace('<%= I18n.locale %>','en').replace('<%= dir %>','ltr').replace('<%= body_class %>','site map-layout')
header=view('_header').split('    <%= content_for :header')[0]
header=header.replace('<%= root_path %>','/')
shutil.copy("minecraft/MinecraftStreetMap.png",dest/"images"/"MinecraftStreetMap.png")
header=re.sub(r'<picture>.*?</picture>\s*<%= t "layouts.project_name.h1" %>', '@@BRAND@@', header, flags=re.S)
assert '@@BRAND@@' in header
header+="""
    <div class="btn-group">
      <a class="btn btn-outline-primary geolink editlink" id="edit" href="/edit/">Edit</a>
      <a class="btn btn-outline-primary geolink" id="history_tab" href="/history">History</a>
      <a class="btn btn-outline-primary geolink" id="export_tab" download="map.osm" href="#">Export</a>
      <button class="btn btn-outline-primary" id="agent_tab" type="button">AI Agent</button>
    </div>
  </nav>
  <nav class="secondary"><a href="/connect">JOSM / API</a> · @@ACCOUNT@@</nav>
</header>"""
layout=view('map')
body=layout[layout.index('  <div id="sidebar">'):layout.index('    <% unless current_user')]
body=re.sub(r'<% if false.*?<% end .*?%>','',body,flags=re.S)
body=body.replace('<%= image_path("searching.gif") %>','/static/ogf/images/searching.gif').replace('<%= t("browse.start_rjs.loading") %>','Loading')
body=re.sub(r'<%.*?%>','',body)+'  </div>\n'
body+=layout[layout.index('  <div id="map-ui">'):layout.index('  <div id="attribution">')]
content=view('_content').split('<% if content_for?')[0].replace('<%= content_for :content_class %>','overlay-sidebar')+body+'</div>'
head="""<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>@@PLANET@@ · OpenGeofiction</title>
<link rel="icon" href="@@FAVICON@@">
<link rel="stylesheet" href="/static/leaflet/leaflet.css"><link rel="stylesheet" href="/static/ogf/screen.css">
<style>
#render-status[hidden]{display:none}
#render-status button{border:none;color:#800000;background:transparent;font-weight:bold}
header nav.secondary{max-width:42%;overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
header h1{max-width:min(42vw,420px);padding:0 12px;display:flex;align-items:center}
header h1 a.geolink{display:block;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
header h1 .realm-logo{display:block;max-width:100%;width:auto;height:34px;object-fit:contain}
header h1 .minecraft-logo{width:228px;height:auto;aspect-ratio:228 / 42;object-fit:cover;object-position:center}
@media(max-width:850px){header nav.secondary{display:none}header h1{max-width:calc(100vw - 218px);font-size:16px;padding:0 6px}}
@media(max-width:400px){header nav.primary{padding:9px 0}header nav.primary .btn{padding:6px}header h1{max-width:calc(100vw - 174px)}}
@media(max-width:850px){#agent_tab{position:fixed;bottom:36px;right:12px;z-index:1100;background:white;color:#234;border-radius:6px}}
</style><link rel="stylesheet" href="/static/ogf/explore.css"></head>"""
site=site.replace('<%= render :partial => "layouts/head" %>',head).replace('<%= render :partial => "layouts/header" %>',header).replace('<%= render :partial => "layouts/content" %>',content)
site+="""
<aside id="render-status" role="status"><span id="carto">Loading map…</span> <button id="retry" hidden>Retry Carto</button></aside>
<template id="credits">@@CREDITS@@</template>
<script src="/static/leaflet/leaflet.js"></script><script src="/static/ogf/map.js"></script><script src="/static/ogf/zoom.js"></script>
<script>@@SCRIPT@@</script><script src="/static/ogf/explore.js"></script><script src="/static/ogf/agent.js"></script></body></html>"""
assert '<%' not in site and 'id="map"' in site and 'id="edit"' in site
(dest/'index.html').write_text(site)
for script in ('map.js','zoom.js','agent.js'):
    subprocess.run(['node','--check',str(dest/script)],check=True)
print('OpenGeofiction browser map',REV)
