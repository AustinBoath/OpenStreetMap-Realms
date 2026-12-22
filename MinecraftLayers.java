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
        const guide=document.createElement('dialog');
        guide.style.cssText='max-width:430px;width:86vw;padding:26px;border:0;border-radius:12px;color:#173f36;background:#fffdf7;box-shadow:0 14px 70px #0005;font:15px/1.5 system-ui';
        guide.innerHTML='<b style="letter-spacing:2px">MINECRAFT SETUP</b>'+
          '<h2 style="margin:8px 0">Your first map</h2>'+
          '<div role="status" style="background:#e8eee4;padding:10px;border-radius:6px">Checking for Minecraft…</div>'+
          '<p><b>1. Connect your game.</b> In the Realms launcher, choose Manage → Minecraft setup. Install the companion, then restart Minecraft Java 26.2 with Fabric, Fabric API and JourneyMap.</p>'+
          '<p><b>2. Visit this Overworld.</b> A live signal confirms the companion is reporting here. Walk around to survey new chunks. Saved maps still work offline.</p>'+
          '<p><b>3. Try Hybrid.</b> Compare roads and rivers with your day map. Choose Edit to trace a town boundary in iD.</p>'+
          '<button type="button">Check again</button> <button type="button" style="background:#173f36;color:white;border:0;border-radius:5px;padding:8px 14px">Explore map</button>';
        document.body.appendChild(guide);
        const help=document.createElement('button');
        help.textContent='Setup guide';
        help.style.cssText='display:block;border:0;color:#ffe1a4;background:none;padding:0;cursor:pointer';
        card.appendChild(help);
        L.DomEvent.disableClickPropagation(card);
        help.onclick=()=>{guide.showModal();survey();};
        guide.querySelector('button').onclick=survey;
        guide.querySelector('button:last-child').onclick=()=>guide.close();
        const guideKey='realms-minecraft-guide-__PLANET__';
        guide.onclose=()=>{try{localStorage.setItem(guideKey,'seen');}catch(e){}};
        try{if(!localStorage.getItem(guideKey))guide.showModal();}catch(e){}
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
          }catch(e){card.querySelector('small').textContent='JourneyMap offline';}
          guide.querySelector("[role=status]").textContent=card.querySelector("small").textContent;
        }
        survey();setInterval(survey,4000);setInterval(()=>{if(map.hasLayer(satellite))satellite.redraw();},15000);
        """;
}
