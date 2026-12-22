package realms;

/** Small server-rendered HTML pages (login, register, viewer, editor bootstrap, JOSM info). */
final class Pages {
    private Pages() {}

    static String h(String s) { return Osm.esc(s == null ? "" : s); }

    static final String CSS = "body{font-family:system-ui,Segoe UI,Arial,sans-serif;margin:0;background:#f4f1ea;color:#222}"
        + ".card{max-width:420px;margin:8vh auto;background:#fff;border-radius:10px;box-shadow:0 2px 14px #0002;padding:26px 30px}"
        + "h1{font-size:1.35rem;margin:.1em 0 .6em}label{display:block;margin:.8em 0 .2em;font-size:.9rem;color:#555}"
        + "input[type=text],input[type=password]{width:100%;box-sizing:border-box;padding:9px 10px;border:1px solid #bbb;border-radius:6px;font-size:1rem}"
        + "button,.btn{display:inline-block;margin-top:1em;padding:9px 16px;border:0;border-radius:6px;background:#3b7a57;color:#fff;font-size:1rem;cursor:pointer;text-decoration:none}"
        + "button.alt,.btn.alt{background:#777}.err{background:#fde3e3;color:#900;padding:8px 10px;border-radius:6px;margin:.6em 0}.muted{color:#777;font-size:.85rem}"
        + "code{background:#eee;padding:2px 5px;border-radius:4px}";

    static String page(String title, String body) {
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>" + h(title)
            + "</title><style>" + CSS + "</style></head><body>" + body + "</body></html>";
    }

    static String hidden(String name, String value) { return "<input type=\"hidden\" name=\"" + h(name) + "\" value=\"" + h(value) + "\">"; }

    static String loginForm(PlanetMeta m, String action, String hiddenFields, String error, String sessionUser, boolean guestOk, boolean canRegister, String title) {
        StringBuilder b = new StringBuilder("<div class=\"card\"><h1>" + h(title) + "</h1><div class=\"muted\">Planet: " + h(m.name) + "</div>");
        if (error != null) b.append("<div class=\"err\">").append(h(error)).append("</div>");
        if (sessionUser != null)
            b.append("<form method=\"post\" action=\"").append(action).append("\">").append(hiddenFields).append(hidden("action", "allow"))
                .append("<button>Continue as ").append(h(sessionUser)).append("</button></form><p class=\"muted\">or sign in as someone else:</p>");
        b.append("<form method=\"post\" action=\"").append(action).append("\">").append(hiddenFields).append(hidden("action", "login"))
            .append("<label>Username</label><input type=\"text\" name=\"username\" autofocus autocomplete=\"username\">")
            .append("<label>Password</label><input type=\"password\" name=\"password\" autocomplete=\"current-password\">")
            .append("<button>Sign in</button></form>");
        if (guestOk)
            b.append("<form method=\"post\" action=\"").append(action).append("\">").append(hiddenFields).append(hidden("action", "guest"))
                .append("<button class=\"alt\">Continue as guest (no account)</button></form>");
        if (canRegister) b.append("<p class=\"muted\">No account? <a href=\"/register\">Create one</a> - no email needed.</p>");
        return page(title + " - " + m.name, b.append("</div>").toString());
    }

    static String registerForm(PlanetMeta m, String error) {
        StringBuilder b = new StringBuilder("<div class=\"card\"><h1>Create an account</h1><div class=\"muted\">Planet: " + h(m.name) + " - no email needed</div>");
        if (error != null) b.append("<div class=\"err\">").append(h(error)).append("</div>");
        b.append("<form method=\"post\" action=\"/register\"><label>Username</label><input type=\"text\" name=\"username\" autofocus>")
            .append("<label>Password</label><input type=\"password\" name=\"password\"><label>Confirm password</label><input type=\"password\" name=\"confirm\">")
            .append("<button>Create account</button></form></div>");
        return page("Register - " + m.name, b.toString());
    }

    static String viewer(PlanetMeta m, String userName) {
        String name = h(m.name);
        String page;
        try{page=java.nio.file.Files.readString(Dirs.web().resolve("ogf/index.html"));}
        catch(java.io.IOException e){throw new IllegalStateException("OpenGeofiction website files missing",e);}
        String account=userName==null?"<a href='/login'>Log in</a>":h(userName)+" · <a href='/logout'>Log out</a>";
        String credits=m.concept()?ConceptImport.CREDIT+" · "+name:(m.type.startsWith("BACKUP_OGF")?"© OpenGeoFiction contributors · ":m.type.startsWith("BACKUP_OSM")?"© OpenStreetMap contributors · ":"")+name;
        String script=""
            + "var m=location.hash.match(/map=(\\d+)\\/(-?[\\d.]+)\\/(-?[\\d.]+)/);"
            + "var z=m?+m[1]:" + m.zoom + ",la=m?+m[2]:" + m.lat + ",lo=m?+m[3]:" + m.lon + ";"
            + "var map=new L.OSM.Map('map',{minZoom:0,maxZoom:19,zoomControl:false,worldCopyJump:true}).setView([la,lo],z);"
            + "map.updateLayers('B');L.OSM.zoom().addTo(map);"
            + "var planetTiles=map.baseLayers[0], osmTiles=map.baseLayers[1], activeBase=planetTiles;"
            + (m.minecraft()?MinecraftLayers.VIEWER.replace("__PLANET__",Integer.toHexString(java.util.Objects.hash(m.id,m.created))):"var layersControl=L.control.layers({'This planet':planetTiles,'OpenStreetMap':osmTiles},{},{position:'topright'}).addTo(map);")
            + "map.on('baselayerchange',function(e){activeBase=e.layer;});"
            + "const retry=document.getElementById('retry');retry.onclick=async()=>{await fetch('/carto-retry',{method:'POST',headers:{'X-Realms-Retry':'1'}});retry.hidden=true;if(activeBase===planetTiles)planetTiles.redraw();};"
            + "function cartoStatus(){fetch('/carto-status',{cache:'no-store'}).then(r=>r.json()).then(s=>{document.getElementById('carto').textContent=s.message;retry.hidden=!s.failed;document.getElementById('render-status').hidden=!s.failed;}).catch(()=>{});}cartoStatus();setInterval(cartoStatus,2000);"
            + "document.getElementById('export_tab').onclick=function(e){const b=map.getBounds();if((b.getNorth()-b.getSouth())*(b.getEast()-b.getWest())>0.25){e.preventDefault();alert('Zoom in to export a smaller area.');return}this.href='/api/0.6/map?bbox='+b.toBBoxString()};"
            + "fetch('/mods.json').then(r=>r.json()).then(mods=>{if(!mods.length)return;"
            + "for(const mod of mods){const style={color:mod.color,weight:3,fillOpacity:.24};"
            + "const layer=L.geoJSON(mod.overlay,{style:()=>style,pointToLayer:(_,p)=>L.circleMarker(p,{...style,radius:7,fillOpacity:.85}),"
            + "onEachFeature:(f,l)=>{if(f.properties?.name){let label=document.createElement('span');label.textContent=f.properties.name;l.bindTooltip(label);}}}).addTo(map);"
            + "const title=document.createElement('span');title.textContent=mod.name;layersControl.addOverlay(layer,title.innerHTML);}});"
            + "function sync(){var c=map.getCenter(),zz=map.getZoom();history.replaceState(null,'','#map='+zz+'/'+c.lat.toFixed(5)+'/'+c.lng.toFixed(5));"
            + "document.getElementById('edit').href='/edit/#map='+Math.max(zz,16)+'/'+c.lat.toFixed(5)+'/'+c.lng.toFixed(5)"
            + (m.minecraft()?"+'&background='+(map.hasLayer(hybrid)?'minecraft-hybrid':map.hasLayer(satellite)?'journeymap':'realms-planet')":"")
            + ";}"
            + "L.control.scale({maxWidth:160,metric:true,imperial:false}).addTo(map);"
            + "map.on('moveend',sync);sync();var tv=null;"
            + "function poll(){fetch('/status.json?since='+(tv===null?'':tv)+'&wait=25').then(function(r){return r.json()}).then(function(s){if(tv!==null&&s.tileVersion!==tv){planetTiles.setUrl('/tiles/{z}/{x}/{y}.png?v='+s.tileVersion);if(typeof hybrid!=='undefined'&&map.hasLayer(hybrid))hybrid.redraw();}tv=s.tileVersion;poll();}).catch(function(){setTimeout(poll,3000);});}poll();"
            + (m.concept() ? conceptViewerLoad() : "")
            ;
        if(m.minecraft())script=script.replace("toFixed(5)","toFixed(7)")
            + "map.on('baselayerchange',sync);";
        String png=m.websiteLogo;
        String icon=png.isEmpty()?"/static/ogf/images/osm_logo.svg":"data:image/png;base64,"+png;
        String brand=png.isEmpty()?name:"<img class='realm-logo' src='"+icon+"' alt='"+name+"'>";
        if(m.minecraft() && png.isEmpty()){
            icon="/static/ogf/images/MinecraftStreetMap.png";
            brand="<img class='realm-logo minecraft-logo' src='"+icon+"' alt='MinecraftStreetMap' title='"+name+"'>";
        }
        var values=java.util.Map.of("SCRIPT",script,"CREDITS",credits,"ACCOUNT",account,"PLANET",name,"BRAND",brand,"FAVICON",icon);
        return java.util.regex.Pattern.compile("@@([A-Z]+)@@").matcher(page)
            .replaceAll(match->java.util.regex.Matcher.quoteReplacement(values.get(match.group(1))));
    }

    /** Concept map viewer: load a local .osm export at its original coordinates. */
    private static String conceptViewerLoad() {
        return ""
            + "var loadCtl=L.control({position:'topleft'});"
            + "loadCtl.onAdd=function(){var d=L.DomUtil.create('div','leaflet-bar');d.style.background='#163c36';d.style.padding='6px';"
            + "d.innerHTML='<button type=button id=load-osm style=\"background:#ffda94;color:#17322d;border:0;border-radius:4px;font:bold 12px system-ui;padding:6px 10px;cursor:pointer\">Load OSM file…</button>"
            + "<input type=file id=load-osm-file accept=.osm,application/xml,text/xml hidden>';"
            + "L.DomEvent.disableClickPropagation(d);return d;};loadCtl.addTo(map);"
            + "document.getElementById('load-osm').onclick=function(){document.getElementById('load-osm-file').click()};"
            + "document.getElementById('load-osm-file').onchange=async function(){var f=this.files&&this.files[0];this.value='';if(!f)return;"
            + "var btn=document.getElementById('load-osm');btn.disabled=true;btn.textContent='Loading…';"
            + "try{var xml=await f.text();var res=await fetch('/concept/import-file?name='+encodeURIComponent(f.name),"
            + "{method:'POST',headers:{'X-Realms-Import':'1','Content-Type':'application/xml'},body:xml});"
            + "var data=await res.json();if(!res.ok){alert(data.message||'Import failed');return;}"
            + "if(data.bounds&&data.bounds!=='0,0,0,0'){var p=data.bounds.split(',').map(Number);"
            + "map.fitBounds([[p[1],p[0]],[p[3],p[2]]],{maxZoom:18,padding:[40,40]});}"
            + "planetTiles.redraw();alert((data.added?data.added+' objects loaded.':'Already imported. ')+'Features keep their original lat/lon from the export.');"
            + "}catch(e){alert('Could not read that file. Use an .osm export.');}"
            + "finally{btn.disabled=false;btn.textContent='Load OSM file…';}};";
    }

    /** The iD editor page, wired to this planet. */
    static String editor(PlanetMeta m) { return editor(m,false); }

    static String editor(PlanetMeta m,boolean desktopSession) {
        double z = Math.max(m.zoom, 16);
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>" + h(m.name) + " - iD</title><link rel=\"stylesheet\" href=\"iD.css\">"
            + "<link rel=\"icon\" href=\"data:image/png;base64,iVBORw0KGgo=\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0,minimum-scale=1.0,maximum-scale=1.0,user-scalable=no\"/>"
            + "<style>html,body{height:100%;margin:0}#id-container{height:100%}</style></head><body><div id=\"id-container\"></div><script>"
            + "try{localStorage.setItem('sawSplash','true');}catch(e){}"
            + "if(!/map=/.test(location.hash)){location.hash='#map=" + (int) z + "/" + m.lat + "/" + m.lon + "';}"
            + "if(!/background=/.test(location.hash)){location.hash=location.hash+'&background="+(m.minecraft()?"journeymap":"realms-planet")+"';}"
            + "var container=document.getElementById('id-container');var s=document.createElement('script');s.src='iD.min.js';s.onload=s.onerror=function(){"
            + "if(typeof iD==='undefined'||!iD.utilDetect().support){container.innerHTML='Sorry, your browser is not supported.';return;}"
            + "var context=iD.coreContext().assetPath('').containerNode(container);window.context=context;"
            + (m.minecraft()?"context.connection().tileZoom(17);":"")
            + (desktopSession?"context.preauth({url:location.origin,apiUrl:location.origin,client_id:'realms-id',access_token:'realms-session'});":"")
            + "context.init();};document.head.appendChild(s);"
            + "</script>" + (m.minecraft()?MinecraftLayers.TRACE:"") + (m.concept()?ConceptImport.toolbar():"") + "</body></html>";
    }

    static String connect(PlanetMeta m, String origin) {
        return page("Connect - " + m.name, "<div class=\"card\" style=\"max-width:640px\"><h1>Connect JOSM or other OSM tools</h1>"
            + "<p>Planet: <b>" + h(m.name) + "</b></p>"
            + "<p>API URL: <code>" + h(origin) + "/api</code></p>"
            + "<p>In JOSM: Preferences &rarr; Connection Settings &rarr; set <b>OSM Server URL</b> to the address above, "
            + "then choose <b>Basic authentication</b> and enter your planet username and password (no email is involved).</p>"
            + "<p>OAuth 2.0 endpoints (for tools that support them): <code>" + h(origin) + "/oauth2/authorize</code> and <code>" + h(origin) + "/oauth2/token</code>.</p>"
            + "<p>Default map position: lat " + m.lat + ", lon " + m.lon + ", zoom " + m.zoom + ".</p>"
            + "<p>Tile URL: <code>" + h(origin) + "/tiles/{z}/{x}/{y}.png</code></p>"
            + "<p><a class=\"btn\" href=\"/\">Back to the map</a></p></div>");
    }
}
