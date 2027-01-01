package realms;
import java.sql.*;
import java.util.*;
import static realms.MinecraftWorld.*;
import static realms.RoadGraph.*;

final class MinecraftRoads {
    private final GeoDb.Bulk b;
    private final Connection c;
    private final Map<P,Integer> features=new HashMap<>();
    private final Map<P,Long> nodes=new HashMap<>();
    private final Map<UUID,Long> old=new HashMap<>();
    private final Map<UUID,Feature> output=new LinkedHashMap<>();
    private record Anchor(P p,long id){}
    private final Map<Long,List<Anchor>> roads=new TreeMap<>();
    private final Map<Long,Map<Integer,Set<P>>> inserts=new TreeMap<>();
    private final Set<P> protectedRoads=new HashSet<>();
    private record Feature(List<P> points,Map<String,String> tags){}
    private MinecraftRoads(GeoDb.Bulk b){this.b=b;c=b.transaction();}

    static void rebuild(GeoDb.Bulk b)throws SQLException{
        var g=new MinecraftRoads(b);
        g.load();g.extract();g.publish();
    }
    private void load()throws SQLException{
        try(var s=c.createStatement();var rs=s.executeQuery("SELECT filename,cells FROM mc_chunks")){
            while(rs.next()){
                var m=CHUNK.matcher(rs.getString(1));if(!m.matches())continue;
                int x=Integer.parseInt(m.group(1))*16,z=Integer.parseInt(m.group(2))*16;
                var v=rs.getBytes(2);
                for(int i=0;i<256;i++)if(v[i]>=4)features.put(new P(x+i%16,z+i/16),(int)v[i]);
            }
        }
        try(var s=c.createStatement();var rs=s.executeQuery("SELECT shape,way_id FROM mc_generated")){
            while(rs.next())old.put((UUID)rs.getObject(1),rs.getLong(2));
        }
        // Retire only legacy roads made by the importer. Edited nodes, relations and named ways survive.
        var remove=new ArrayList<Long>();
        try(var s=c.createStatement();var rs=s.executeQuery("""
            SELECT w.id,w.tags,cs.tags FROM ways w JOIN changesets cs ON cs.id=w.changeset
            WHERE w.visible AND w.version=1 AND NOT EXISTS (SELECT 1 FROM mc_generated g WHERE g.way_id=w.id)
            AND w.tags LIKE '%highway%'
            """)){
            while(rs.next()){
                var tags=GeoDb.decTags(rs.getString(2));
                String note=GeoDb.decTags(rs.getString(3)).get("comment");
                if("Minecraft".equals(tags.get("source"))&&tags.containsKey("highway")&&!tags.containsKey("name")&&
                   ("Minecraft • Overworld survey".equals(note)||"Minecraft • JourneyMap surface survey".equals(note)))remove.add(rs.getLong(1));
            }
        }
        MinecraftWater.remove(c,remove);
        try(var s=c.createStatement();var rs=s.executeQuery("""
            SELECT w.id,n.lon,n.lat,n.id,w.tags FROM ways w JOIN way_nodes wn ON wn.way_id=w.id JOIN nodes n ON n.id=wn.node_id
            WHERE w.visible AND w.tags LIKE '%highway%' AND (w.version>1 OR NOT EXISTS
            (SELECT 1 FROM mc_generated g WHERE g.way_id=w.id)) ORDER BY w.id,wn.seq
            """)){
            long id=-1;P last=null;
            while(rs.next()){
                P p=new P((int)Math.floor(rs.getInt(2)/1e7/lon(1)),(int)Math.floor(rs.getInt(3)/1e7/lat(1)));
                var tags=GeoDb.decTags(rs.getString(5));
                if("Minecraft".equals(tags.get("source"))&&!tags.containsKey("tunnel")&&!tags.containsKey("bridge")&&!tags.containsKey("layer")){
                    P exact=new P((int)Math.round(2*rs.getInt(2)/1e7/lon(1)),(int)Math.round(2*rs.getInt(3)/1e7/lat(1)));
                    roads.computeIfAbsent(rs.getLong(1),k->new ArrayList<>()).add(new Anchor(exact,rs.getLong(4)));
                }
                if(id==rs.getLong(1)&&last!=null){
                    int length=(int)Math.ceil(last.dist(p));
                    for(int i=0;i<=length&&i<4000;i++){
                        double f=i/(double)Math.max(1,length);
                        P q=new P((int)Math.round(last.x()+f*(p.x()-last.x())),(int)Math.round(last.z()+f*(p.z()-last.z())));
                        protectedRoads.add(q);for(int k=0;k<8;k++)protectedRoads.add(q.step(k));
                    }
                }
                last=p;id=rs.getLong(1);
            }
        }
    }
    int kind(P p){return features.getOrDefault(p,0);}
    boolean paved(P p){return kind(p)==5||kind(p)==10;}
    void findRunways(Set<P> surface){
        // A runway has a wide continuous paved cross section and white centre markings.
        for(int d:new int[]{0,2}){
            var candidates=new TreeSet<P>();
            for(P p:surface){
                boolean full=true;
                for(int i=-5;i<=5;i++){
                    P q=new P(p.x()+i*DX[d+2],p.z()+i*DZ[d+2]);
                    if(!paved(q)&&kind(q)!=6){full=false;break;}
                }
                if(full)candidates.add(p);
            }
            for(P p:candidates){
                if(candidates.contains(p.step(d+4)))continue;
                int length=0,marks=0;P end=p;
                while(candidates.contains(end)){
                    if(kind(end)==6)marks++;
                    length++;end=end.step(d);
                }
                if(length<45||marks<3)continue;
                P a=p,b=end.step(d+4);
                for(int j=0;j<12&&paved(a.step(d+4));j++)a=a.step(d+4);
                for(int j=0;j<12&&paved(b.step(d));j++)b=b.step(d);
                emit(List.of(a,b),Map.of("aeroway","runway","surface","paved","source","Minecraft"));
                for(int i=0;i<length;i++)for(int k=-5;k<=5;k++)
                    surface.remove(new P(p.x()+i*DX[d]+k*DX[d+2],p.z()+i*DZ[d]+k*DZ[d+2]));
            }
        }
    }
    void extract(){
        Set<P> surface=new HashSet<>(),beaches=new HashSet<>(),roofs=new HashSet<>(),rails=new HashSet<>();
        for(var e:features.entrySet()){
            P p=e.getKey();
            switch(e.getValue()){
                case 4,5,10 ->surface.add(p);
                case 6 ->{if(paved(p.step(0))&&paved(p.step(4))||paved(p.step(2))&&paved(p.step(6)))surface.add(p);}
                case 7 ->beaches.add(p);
                case 8 ->roofs.add(p);
                case 9 ->rails.add(p);
            }
        }
        findRunways(surface);
        // Only patch tiny, straight interruptions backed by three matching cells on BOTH sides.
        Set<P> gaps=new HashSet<>();
        for(P p:surface)for(int d:new int[]{0,2}){
            if(kind(p)!=4||surface.contains(p.step(d))||!surface.contains(p.step(d+4))||!surface.contains(p.step(d+4).step(d+4)))continue;
            P q=p.step(d);
            for(int n=1;n<=2;n++){
                q=q.step(d);
                if(surface.contains(q)){
                    if(kind(q)==kind(p)&&surface.contains(q.step(d))&&surface.contains(q.step(d).step(d))){
                        gaps.add(p.step(d));if(n==2)gaps.add(p.step(d).step(d));
                    }
                    break;
                }
            }
        }
        surface.addAll(gaps);
        trace(surface,line->{
            int paved=0,overlap=0;
            for(P p:line){
                if(kind(p)==5||kind(p)==6||kind(p)==10)paved++;
                if(protectedRoads.contains(p))overlap++;
            }
            boolean hard=paved*2>line.size();
            if(overlap*2>line.size()||overlap>0&&line.size()<=3&&line.getFirst().dist(line.getLast())<5)return;
            if(hard&&line.size()<11&&adjacent(surface,line.getFirst()).size()<=2&&adjacent(surface,line.getLast()).size()<=2)return;
            int begin=0;
            for(int i=1;i<=line.size();i++){
                if(i<line.size()&&(kind(line.get(i))==10)==(kind(line.get(begin))==10))continue;
                int end=Math.min(i+1,line.size());
                if(end-begin>=2){
                    var tags=new TreeMap<String,String>();
                    tags.put("highway",hard?"unclassified":"track");tags.put("surface",hard?"paved":"gravel");tags.put("source","Minecraft");
                    if(kind(line.get(begin))==10){tags.put("bridge","yes");tags.put("layer","1");}
                    emit(simplify(line.subList(begin,end),1.6),tags);
                }
                begin=i;
            }
        });
        trace(rails,line->{if(line.size()>1)emit(simplify(line,1),Map.of("railway","rail","source","Minecraft"));});
        areas(beaches,true);areas(roofs,false);
    }
    // Walk the actual perimeter of each four-connected beach or roof, never its bounding rectangle.
    void areas(Set<P> mask,boolean beach){
        while(!mask.isEmpty()){
            P first=mask.iterator().next();
            var queue=new ArrayDeque<P>();queue.add(first);mask.remove(first);
            var edges=new TreeMap<P,P>();int count=0,minX=first.x(),maxX=minX,minZ=first.z(),maxZ=minZ;
            boolean station=false,ambiguous=false;
            while(!queue.isEmpty()){
                var p=queue.remove();count++;int x=p.x(),z=p.z();
                minX=Math.min(minX,x);maxX=Math.max(maxX,x);minZ=Math.min(minZ,z);maxZ=Math.max(maxZ,z);
                P[] corners={p,p.step(2),p.step(3),p.step(4)};
                for(int i=0;i<4;i++){
                    P q=p.step(i*2);
                    if(kind(q)==(beach?7:8)){if(mask.remove(q))queue.add(q);}
                    else if(edges.put(corners[i],corners[(i+1)%4])!=null)ambiguous=true;
                    if(!beach&&kind(q)==9)station=true;
                }
            }
            if(count<16||edges.isEmpty()||ambiguous)continue;
            if(!beach&&(maxX-minX<3||maxZ-minZ<3||count<.65*(maxX-minX+1)*(maxZ-minZ+1)))continue;
            P start=edges.firstKey(),at=start;var ring=new ArrayList<P>();
            do{ring.add(at);at=edges.remove(at);}while(at!=null&&!at.equals(start));
            if(at==null)continue;
            ring.add(start);
            var poly=simplify(ring,beach?1.25:.6);
            if(poly.size()>GeoDb.MAX_WAY_NODES)continue;
            var tags=new TreeMap<String,String>();tags.put("source","Minecraft");
            if(beach)tags.put("natural","beach");
            else{tags.put("building","yes");if(station){tags.put("railway","station");tags.put("fixme","Check station inferred from adjacent track");}}
            emit(poly,tags);
        }
    }
    void emit(List<P> line,Map<String,String> tags){
        boolean area=tags.containsKey("natural")||tags.containsKey("building");
        for(int i=0;i<line.size()-1;i+=GeoDb.MAX_WAY_NODES-1){
            var points=line.subList(i,Math.min(line.size(),i+GeoDb.MAX_WAY_NODES)).stream()
                .map(p->new P(2*p.x()+(area?0:1),2*p.z()+(area?0:1))).toList();
            if(tags.containsKey("highway")&&!tags.containsKey("bridge")&&!aRing(points)){
                points=new ArrayList<>(points);
                P a=join(points.getFirst(),points.get(1)),z=join(points.getLast(),points.get(points.size()-2));
                points.set(0,a);points.set(points.size()-1,z);
                if(a.equals(z)&&points.size()<=3)continue;
            }
            var shape=UUID.nameUUIDFromBytes((new TreeMap<>(tags).toString()+points).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            output.put(shape,new Feature(points,tags));
        }
    }
    // Project perpendicular approach roads onto existing, at-grade Minecraft ways.
    // Permit longer gaps only where a matching opposite arm is visible.
    P join(P end,P prev){
        double best=27;
        P result=end;
        long target=-1;int seq=-1;
        for(var e:roads.entrySet()){
            var list=e.getValue();
            for(int i=1;i<list.size();i++){
                P a=list.get(i-1).p,b=list.get(i).p;
                double dx=b.x()-a.x(),dz=b.z()-a.z(),length=Math.hypot(dx,dz);
                if(length==0||Math.abs(dx*(end.x()-prev.x())+dz*(end.z()-prev.z()))>.55*length*end.dist(prev))continue;
                double t=((end.x()-a.x())*dx+(end.z()-a.z())*dz)/(length*length);
                if(t<0||t>1)continue;
                P q=new P((int)Math.round(a.x()+dx*t),(int)Math.round(a.z()+dz*t));
                double dist=end.dist(q);
                if(dist>=best||dist>4&&prev.dist(q)<prev.dist(end))continue;
                if(dist>9){
                    boolean opposite=false;
                    for(int step=1;step<=6;step++){
                        P beyond=new P((int)Math.floor(q.x()*.5+step*(q.x()-end.x())/dist),(int)Math.floor(q.z()*.5+step*(q.z()-end.z())/dist));
                        if(kind(beyond)==4||paved(beyond)){opposite=true;break;}
                    }
                    if(!opposite)continue;
                }
                if(q.dist(a)<5)q=a;else if(q.dist(b)<5)q=b;
                best=dist;target=e.getKey();seq=i;result=q;
            }
        }
        if(target!=-1){
            var set=inserts.computeIfAbsent(target,k->new TreeMap<>()).computeIfAbsent(seq,k->new TreeSet<>());
            for(P prior:set)if(prior.dist(result)<5)return prior;
            set.add(result);
        }
        return result;
    }
    void connect()throws SQLException{
        for(var e:inserts.entrySet()){
            var anchors=roads.get(e.getKey());
            List<Long> refs=new ArrayList<>();refs.add(anchors.getFirst().id);
            for(int i=1;i<anchors.size();i++){
                P a=anchors.get(i-1).p,bp=anchors.get(i).p;
                for(P q:e.getValue().getOrDefault(i,Set.of()).stream().sorted(Comparator.comparingDouble(a::dist)).toList()){
                    Long id=nodes.get(q);
                    if(id!=null&&!q.equals(a)&&!q.equals(bp)&&!refs.getLast().equals(id))refs.add(id);
                }
                refs.add(anchors.get(i).id);
            }
            if(refs.size()>anchors.size())b.addJunctions(e.getKey(),refs.stream().mapToLong(Long::longValue).toArray());
        }
    }
    void publish()throws SQLException{
        var keep=new HashSet<>(old.keySet());keep.retainAll(output.keySet());
        for(UUID match:keep){old.remove(match);output.remove(match);}
        MinecraftWater.remove(c,old.values());
        try(var s=c.createStatement()){
            s.executeUpdate("DELETE FROM mc_generated WHERE NOT EXISTS(SELECT 1 FROM ways WHERE ways.id=mc_generated.way_id)");
            s.executeUpdate("DELETE FROM mc_roads");
            s.executeUpdate("MERGE INTO meta(k,v) KEY(k) VALUES('mc.graph','2')");
            // Retained geometry can supply a shared junction even when only one arm changes.
            try(var r=s.executeQuery("""
                SELECT n.lon,n.lat,n.id FROM nodes n JOIN way_nodes wn ON n.id=wn.node_id
                JOIN ways w ON w.id=wn.way_id WHERE w.visible AND w.tags LIKE '%highway%' AND n.visible
                """)){
                while(r.next()){
                    int x=(int)Math.round(2*r.getInt(1)/1e7/lon(1));
                    int z=(int)Math.round(2*Math.log(Math.tan(Math.PI/4-Math.toRadians(r.getInt(2)/1e7)/2))*R);
                    nodes.put(new P(x,z),r.getLong(3));
                }
            }
        }
        try(var add=c.prepareStatement("INSERT INTO mc_generated VALUES(?,?)")){
            for(var entry:output.entrySet()){
                Feature f=entry.getValue();
                long[] ids=new long[f.points.size()];int[] coords=new int[ids.length*2];
                for(int i=0;i<ids.length;i++){
                    P p=f.points.get(i);
                    int la=coords[i*2]=(int)Math.round(lat(p.z()*.5)*1e7);
                    int lo=coords[i*2+1]=(int)Math.round(lon(p.x()*.5)*1e7);
                    Long id=nodes.get(p);if(id==null){id=b.node(la,lo,Map.of());nodes.put(p,id);}
                    ids[i]=id;
                }
                long id=b.way(ids,coords,f.tags);
                add.setObject(1,entry.getKey());add.setLong(2,id);add.addBatch();
            }
            add.executeBatch();b.flush();connect();
        }
    }
}
