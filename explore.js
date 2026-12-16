(() => {
  const control=L.control({position:'topleft'});
  const box=L.DomUtil.create('section','realm-find');
  control.onAdd=()=>box;
  control.addTo(map);
  L.DomEvent.disableClickPropagation(box);
  L.DomEvent.disableScrollPropagation(box);
  box.innerHTML=`
    <form><input id="place" type="search" autocomplete="off" aria-label="Search this realm" placeholder="Search this realm">
    <button title="Search" aria-label="Search">Go</button>
    <button id="directions" type="button" aria-expanded="false">Directions</button></form>
    <div id="matches" aria-live="polite"></div>
    <div id="planner" hidden>
      <div class="profiles"><select aria-label="Travel mode"><option value="car">Car</option><option value="bike">Bicycle</option><option value="walk">Walk</option></select>
      <button id="reverse">Reverse</button><button id="clear-route">Clear</button></div>
      <button class="endpoint">A · Choose start</button><button class="endpoint">B · Choose destination</button>
      <div id="journey" role="status"></div>
    </div>`;
  const get=s=>box.querySelector(s), field=get('input'), matches=get('#matches'), planner=get('#planner');
  const ends=[...box.querySelectorAll('.endpoint')], points=[null,null], pins=[null,null];
  let active=0, worker, line, marker, timer, serial=0;
  function resetLine(){
    worker?.terminate();
    if(line)line.remove();
    line=null;
  }
  function choose(k){
    active=k;
    ends.forEach((b,i)=>b.classList.toggle('picking',i===k));
    get('#journey').textContent=k===null?'':'Click the map or select a search result.';
  }
  function draw(){
    resetLine();
    pins.forEach((p,i)=>{
      p?.remove();
      const item=points[i],letter=i?'B':'A';
      ends[i].textContent=letter+' · '+(item?.name||(i?'Choose destination':'Choose start'));
      if(item)pins[i]=L.marker(item.loc,{icon:L.divIcon({className:'realm-pin',html:letter,iconSize:[26,26]})}).addTo(map);
    });
    if(!points.every(Boolean))return choose(points[0]?1:0);
    choose(null);
    const status=get('#journey');
    status.textContent='Finding a route…';
    worker=new Worker('/static/ogf/router.js');
    worker.onerror=()=>status.textContent='Routing unavailable. Try again.';
    worker.onmessage=({data})=>{
      if(data.error){status.textContent=data.error;return;}
      line=L.polyline(data.line,{weight:6,color:'#2464bd',opacity:.9}).addTo(map);
      map.fitBounds(line.getBounds(),{maxZoom:18,padding:[36,36],paddingTopLeft:[40,235]});
      const dist=data.distance<1000?Math.round(data.distance)+' m':(data.distance/1000).toFixed(1)+' km';
      status.textContent=dist+' · about '+Math.max(1,Math.round(data.seconds/60))+' min on mapped roads and paths';
    };
    worker.postMessage({points:points.map(p=>p.loc),mode:get('select').value});
  }
  function pick(loc,name){
    if(active===null)return;
    points[active]={loc,name:name||loc.map(n=>n.toFixed(5)).join(', ')};
    draw();
  }
  get('#directions').onclick=function(){
    planner.hidden=!planner.hidden;
    this.setAttribute('aria-expanded',!planner.hidden);
    marker?.remove();
    matches.replaceChildren();
    if(planner.hidden){resetLine();pins.forEach(p=>p?.remove());}
    else draw();
  };
  ends.forEach((b,k)=>b.onclick=()=>choose(k));
  map.on('click',e=>{
    matches.replaceChildren();
    if(!planner.hidden)pick([e.latlng.lat,e.latlng.lng]);
  });
  get('select').onchange=draw;
  get('#reverse').onclick=()=>{points.reverse();draw();};
  get('#clear-route').onclick=()=>{points.fill(null);draw();};
  async function search(){
    const id=++serial,q=field.value.trim();
    matches.replaceChildren();
    if(!q){marker?.remove();return;}
    matches.textContent='Searching…';
    try{
      const res=await fetch('/places.json?q='+encodeURIComponent(q));
      if(!res.ok)throw Error();
      const data=await res.json();
      if(id!==serial)return;
      matches.replaceChildren();
      if(!data.length)matches.textContent='No matches in this realm.';
      for(const [name,kind,lat,lon] of data){
        const b=document.createElement('button');
        b.textContent=name+' · '+kind.replaceAll('_',' ');
        b.title=lat.toFixed(5)+', '+lon.toFixed(5);
        b.onclick=()=>{
          ++serial;
          matches.replaceChildren();
          marker?.remove();
          if(!planner.hidden){
            if(active===null)choose(1);
            pick([lat,lon],name);
            field.value='';
            if(points.every(Boolean))return;
          }else{
            field.value=name;
            const label=document.createElement('strong');
            label.textContent=name;
            marker=L.marker([lat,lon]).addTo(map).bindPopup(label).openPopup();
          }
          map.setView([lat,lon],({country:5,state:8,city:12,town:13,village:14})[kind]||16);
        };
        matches.append(b);
      }
    }catch(e){if(id===serial)matches.textContent='Search unavailable. Please try again.';}
  }
  field.oninput=()=>{++serial;clearTimeout(timer);timer=setTimeout(search,220);};
  get('form').onsubmit=e=>{e.preventDefault();clearTimeout(timer);search();};
})();
