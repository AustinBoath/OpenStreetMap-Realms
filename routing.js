// Bundled at build time. Routing runs in a local worker, independent of public road networks.
import createGraph from 'ngraph.graph';
import {aStar} from 'ngraph.path';
function metres(a,b){
  const rad=Math.PI/180;
  const h=Math.sin((b[0]-a[0])*rad/2)**2+Math.cos(a[0]*rad)*Math.cos(b[0]*rad)*Math.sin((b[1]-a[1])*rad/2)**2;
  return 12742000*Math.asin(Math.sqrt(Math.min(1,h)));
}
function directions(t,mode){
  const h=t.highway, car=mode==='car', bike=mode==='bike';
  if(!h || t.area==='yes'||/^(proposed|construction|abandoned|razed|platform|raceway|bus_guideway|corridor)$/.test(h))return 0;
  const access=car?t.motorcar??t.motor_vehicle??t.vehicle??t.access:bike?t.bicycle??t.vehicle??t.access:t.foot??t.access;
  if(/^(no|private|customers|agricultural|forestry|use_sidepath|dismount)$/.test(access))return 0;
  const permit=car?t.motorcar??t.motor_vehicle:bike?t.bicycle:t.foot;
  if(!/^(yes|designated|permissive)$/.test(permit)){
    if(car && !/^(motorway|trunk|primary|secondary|tertiary)(_link)?$|^(residential|service|living_street|unclassified|road|track)$/.test(h))return 0;
    if(!car && (/^motorway/.test(h)||t.motorroad==='yes'))return 0;
    if(bike && /^(footway|steps|pedestrian|bridleway)$/.test(h))return 0;
    if(!car&&!bike && h==='cycleway')return 0;
  }
  let one=t.oneway??(t.junction==='roundabout'||h==='motorway'?'yes':'no');
  if(bike)one=t['oneway:bicycle']??(t.cycleway?.startsWith('opposite')?'no':one);
  if(!car&&!bike)one=t['oneway:foot']??'no';
  return one==='-1'?2:/^(yes|true|1)$/.test(one)?1:3;
}
function route(ways,points,mode){
  const graph=createGraph(), best=points.map(()=>({dist:1500})), edges=[];
  for(const [tags,...nodes] of ways){
    const dir=directions(tags,mode);
    if(!dir)continue;
    let speed=mode==='walk'?4.8:mode==='bike'?16:
      ({motorway:95,trunk:75,primary:55,secondary:50,service:20,track:12})[tags.highway]||35;
    if(mode==='car' && /^\d+$/.test(tags.maxspeed))speed=Math.min(speed,+tags.maxspeed||speed);
    for(let i=1;i<nodes.length;i++){
      const a=nodes[i-1],b=nodes[i];
      if(a[0]===b[0])continue;
      const edge={a,b,dir,speed};
      edges.push(edge);
      points.forEach(([lat,lon],k)=>{
        const scale=Math.cos(lat*Math.PI/180),dy=b[1]-a[1],dx=(b[2]-a[2])*scale;
        const t=Math.max(0,Math.min(1,((lat-a[1])*dy+(lon-a[2])*scale*dx)/(dx*dx+dy*dy||1)));
        const loc=[a[1]+dy*t,a[2]+(b[2]-a[2])*t],dist=metres([lat,lon],loc);
        if(dist<best[k].dist)best[k]={edge,t,dist,node:['pin'+k,...loc]};
      });
    }
  }
  if(best.some(p=>!p.node))throw Error('No accessible road or path within 1.5 km of a point.');
  for(const edge of edges){
    const chain=[edge.a,...best.filter(p=>p.edge===edge).sort((a,b)=>a.t-b.t).map(p=>p.node),edge.b];
    for(const [id,lat,lon] of chain)if(!graph.getNode(id))graph.addNode(id,[lat,lon]);
    for(let i=1;i<chain.length;i++){
      const a=chain[i-1][0],b=chain[i][0],m=metres(graph.getNode(a).data,graph.getNode(b).data);
      const seconds=m*3.6/edge.speed;
      if(edge.dir&1)graph.addLink(a,b,seconds);
      if(edge.dir&2)graph.addLink(b,a,seconds);
      // An endpoint exactly at an intersection can use every connected street.
      if(m<0.01&&edge.dir!==3)graph.addLink(edge.dir===1?b:a,edge.dir===1?a:b,0);
    }
  }
  const path=aStar(graph,{oriented:true,distance:(a,b,l)=>l.data,heuristic:(a,b)=>metres(a.data,b.data)*3.6/100})
    .find('pin0','pin1').reverse();
  if(!path.length)throw Error('No connected route for this mode. Check the mapped roads or try another mode.');
  let distance=0,seconds=0;
  for(let i=1;i<path.length;i++){
    distance+=metres(path[i-1].data,path[i].data);
    seconds+=graph.getLink(path[i-1].id,path[i].id).data;
  }
  return {line:path.map(n=>n.data),distance,seconds};
}
self.onmessage=async({data:{points,mode}})=>{
  try{
    const [[a,b],[c,d]]=points, pad=Math.max(.025,Math.max(Math.abs(a-c),Math.abs(b-d))*.35);
    const box=[Math.max(-180,Math.min(b,d)-pad),Math.max(-90,Math.min(a,c)-pad),
      Math.min(180,Math.max(b,d)+pad),Math.min(90,Math.max(a,c)+pad)];
    const res=await fetch('/network.json?bbox='+box.join(','));
    if(!res.ok)throw Error(await res.text());
    self.postMessage(route(await res.json(),points,mode));
  }catch(e){self.postMessage({error:e.message});}
};
