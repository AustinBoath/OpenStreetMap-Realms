package realms;

final class MinecraftLayers {
    static final String IMAGERY="""
        [{"id":"journeymap","name":"Satellite","type":"tms","template":"/minecraft/{zoom}/{x}/{y}.png",
          "zoomExtent":[14,22],"default":true,"best":true,"category":"photo","description":"Minecraft Overworld • 1 block = 1 m"},
         {"id":"minecraft-hybrid","name":"Hybrid","type":"tms","template":"/minecraft/hybrid/{zoom}/{x}/{y}.png",
          "zoomExtent":[14,19],"category":"photo","description":"Satellite with Carto features"},
         {"id":"realms-planet","name":"Carto","type":"tms","template":"/tiles/{zoom}/{x}/{y}.png",
          "zoomExtent":[0,19],"category":"map"}]
        """;

    static final String TRACE="""
        <style>
        body #id-container{height:calc(100% - 42px)}
        #mc-tools{display:flex;align-items:center;gap:6px;box-sizing:border-box;height:42px;padding:5px 10px;
          font:13px system-ui;color:white;background:#163c36;overflow:auto;white-space:nowrap}
        #mc-tools button{background:#fff;color:#153b33;padding:5px 10px;border:0;border-radius:4px;font:inherit;cursor:pointer}
        #mc-tools button[aria-pressed=true]{background:#ffd585}
        #mc-tools button:disabled{opacity:.6}
        #mc-note{margin-left:6px}
        #id-container .main-map,#id-container .layer-background{background-color:#d8e2da}
        </style>
        <div id="mc-tools" role="toolbar" aria-label="Minecraft editing">
          <button data-source="realms-planet">Carto</button><button data-source="journeymap">Satellite</button><button data-source="minecraft-hybrid">Hybrid</button>
          <button data-pane="background">Backgrounds</button><button data-pane="map-data">Layers</button>
          <button data-operation="Continue" title="Select a line endpoint first">Continue line</button>
          <button data-operation="Merge" title="Shift-select two lines with a shared endpoint">Join lines</button>
          <button id="mc-back" hidden>Back to editing</button>
          <span id="mc-note" role="status">Opening iD…</span>
        </div>
        <script>
        (function(){
          const bar=document.querySelector('#mc-tools'),note=document.querySelector('#mc-note'),back=document.querySelector('#mc-back');
          document.body.prepend(bar);
          const buttons=bar.querySelectorAll('button');
          let last='',until=0;
          function tell(message){note.textContent=message;until=Date.now()+4500;}
          function update(){
            const c=window.context,mode=c?.mode?.()?.id;
            for(const button of buttons)button.disabled=!mode || (mode==='save' && button!==back);
            if(!mode)return;
            const bg=c.background().baseLayerSource()?.id;
            for(const button of bar.querySelectorAll('[data-source]'))button.setAttribute('aria-pressed',String(button.dataset.source===bg));
            const busy=mode==='save';
            back.hidden=!busy || c.uploader().isSaving();
            if(last!==mode)until=0;
            last=mode;
            if(Date.now()<until)return;
            const label=busy?(c.uploader().isSaving()?'Uploading…':'Finish sign-in, resolve errors and add a comment.'):
              !c.editableDataEnabled()?'Zoom in to edit and enable OSM data in Layers.':
              mode==='draw-line'?'Click to add points. Enter finishes the line.':
              mode==='select'?'Select an endpoint to continue, or Shift-select connected lines.':
              bg==='journeymap'?'Trace explored areas or switch to Carto.':'Draw a closed line for a border and tag boundary=administrative.';
            if(note.textContent!==label)note.textContent=label;
          }
          bar.onclick=function(e){
            const b=e.target.closest('button'),c=window.context;
            if(!b || b.disabled || !c)return;
            b.blur();
            if(b===back){if(!c.uploader().isSaving())c.enter(iD.modeBrowse(c));return;}
            const {source,pane,operation}=b.dataset;
            if(source){
              const bg=c.background(),layer=bg.findSource(source);
              if(layer)bg.baseLayerSource(layer);
              else tell('Background unavailable. Reopen the editor.');
            }else if(pane){
              const panel=c.container().select('.map-panes .'+pane+'-pane');
              if(!panel.empty())c.ui().togglePanes(panel.classed('shown')?undefined:panel);
            }else{
              const ids=c.selectedIDs(),join=operation==='Merge';
              const help=join?'Shift-select two lines sharing an endpoint.':'Select a single endpoint of an open line.';
              if(c.mode().id!=='select'||!ids.length||join && (ids.length!==2||ids.some(id=>c.entity(id).geometry(c.graph())!=='line')))return tell(help);
              if(join){
                const [a,b]=ids.map(id=>c.entity(id));
                if(![a.first(),a.last()].some(id=>id===b.first() || id===b.last()))return tell(help);
              }
              const op=iD['operation'+operation](c,ids);
              if(!op.available() || op.disabled())return tell(help);
              c.ui().closeEditMenu();op();
            }
            update();
          };
          update();setInterval(update,350);
        })();
        </script>
        """;

    static final String VIEWER="""
        map.setMinZoom(14);
        const satellite=L.tileLayer('/minecraft/{z}/{x}/{y}.png',
          {minZoom:14,maxZoom:19,noWrap:true,attribution:'JourneyMap'});
        const hybrid=L.tileLayer('/minecraft/hybrid/{z}/{x}/{y}.png',
          {minZoom:14,maxZoom:19,noWrap:true,attribution:'JourneyMap + Realms'});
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
          '<p><b>2. Map a save offline.</b> Choose Manage → Scan saved Minecraft world. Read all existing chunks or draw an ocean around a rectangle. The save stays untouched.</p>'+
          '<p><b>3. Try Hybrid.</b> Compare roads and rivers with your day map. Choose Edit to trace a town boundary in iD.</p>'+
          '<p><b>4. Show your location in Minecraft.</b> Name a closed boundary and set boundary=administrative. Set admin_level to 8 for a town, 4 for a state or 2 for a country. Save to refresh the HUD.</p>'+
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
        survey();setInterval(survey,4000);setInterval(()=>{for(const layer of [satellite,hybrid])if(map.hasLayer(layer))layer.redraw();},15000);
        """;
}
