package realms;

final class MinecraftLayers {
    static final String IMAGERY="""
        [{"id":"journeymap","name":"Trace JourneyMap","type":"tms","template":"/minecraft/{zoom}/{x}/{y}.png",
          "zoomExtent":[14,22],"default":true,"best":true,"category":"photo","description":"Minecraft Overworld • 1 block = 1 m"},
         {"id":"realms-planet","name":"Carto","type":"tms","template":"/tiles/{zoom}/{x}/{y}.png",
          "zoomExtent":[0,19],"category":"map"}]
        """;

    static final String TRACE="""
        <details style="position:fixed;top:76px;right:64px;background:#fff;color:#153f32;border-radius:6px;
          box-shadow:0 2px 10px #0003;padding:10px;z-index:500;max-width:260px;font:14px/1.5 system-ui">
          <summary style="cursor:pointer;font-weight:600">Trace JourneyMap</summary>
          Choose <b>Trace JourneyMap</b> or <b>Carto</b> in Background settings.
          Draw a closed line around a town or state. Under Tags, set
          <b>boundary=administrative</b> and <b>admin_level=8</b> for a town or <b>4</b> for a state.
          Add a name and save to this realm.
        </details>
        """;

    static final String VIEWER="""
        map.setMinZoom(14);
        const satellite=L.tileLayer('/minecraft/{z}/{x}/{y}.png',
          {minZoom:14,maxZoom:19,noWrap:true,attribution:'JourneyMap'});
        const ink=L.tileLayer('/tiles/{z}/{x}/{y}.png',{opacity:0.54,maxZoom:19,zIndex:3});
        const hybrid=L.layerGroup([satellite,ink]);
        var layersControl=L.control.layers({Carto:planetTiles,Satellite:satellite,Hybrid:hybrid},
          {},{position:'topright',collapsed:false}).addTo(map);
        const info=L.control({position:'bottomleft'});
        const card=L.DomUtil.create('div');
        card.style.cssText='padding:9px 14px;background:#173f36;color:white;border-radius:6px;font:13px/1.6 system-ui;box-shadow:0 2px 8px #0003';
        card.innerHTML='<b>Minecraft</b> · <span></span><br><small>Connecting to JourneyMap…</small>';
        info.onAdd=()=>card;info.addTo(map);
        function blocks(c){
          const p=L.CRS.EPSG3857.project(c);
          card.querySelector('span').textContent='X '+Math.floor(p.x)+'   Z '+Math.floor(-p.y);
        }
        blocks(map.getCenter());
        map.on('mousemove',e=>blocks(e.latlng));
        map.on('moveend',()=>blocks(map.getCenter()));
        async function survey(){
          try {
            const r=await fetch('/minecraft/status',{cache:'no-store'});
            if(!r.ok)throw Error();
            card.querySelector('small').textContent=await r.text();
            if(map.hasLayer(satellite))satellite.redraw();
          }catch(e){card.querySelector('small').textContent='JourneyMap offline';}
        }
        survey();setInterval(survey,15000);
        """;
}
