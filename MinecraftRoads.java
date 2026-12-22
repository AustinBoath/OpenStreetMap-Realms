package realms;

import java.sql.*;
import java.util.*;
import static realms.MinecraftWorld.*;

/** Collapse the cross-section of a road to one centreline, in half-block coordinates. */
final class MinecraftRoads {
    record Cell(int x,int z) {}
    record Strip(int along,int middle,int width,int material) {}
    private final Map<Cell,byte[]> grid=new HashMap<>();
    private final Map<Cell,Long> nodes=new HashMap<>();
    private final GeoDb.Bulk b;
    private MinecraftRoads(GeoDb.Bulk b){this.b=b;}

    static void scan(GeoDb.Bulk b,List<Chunk> batch,PreparedStatement find)throws SQLException {
        var roads=new MinecraftRoads(b);
        for(var c:batch)roads.grid.put(new Cell(c.x(),c.z()),c.cells());
        // A strip can first exceed 10 m when a neighbouring chunk is visited.
        for(var c:batch){
            boolean road=false;
            for(byte v:c.cells())if(v==4 || v==5){road=true;break;}
            if(!road)continue;
            for(int x=c.x()-1;x<=c.x()+1;x++)for(int z=c.z()-1;z<=c.z()+1;z++){
                var key=new Cell(x,z);
                if(roads.grid.containsKey(key))continue;
                find.setString(1,x+","+z+".bin");
                try(var r=find.executeQuery()){if(r.next())roads.grid.put(key,r.getBytes(1));}
            }
        }
        try(var seen=b.transaction().prepareStatement("SELECT 1 FROM mc_roads WHERE edge=?");
            var save=b.transaction().prepareStatement("INSERT INTO mc_roads VALUES(?)")){
            for(boolean vertical:new boolean[]{true,false})roads.trace(vertical,seen,save);
        }
    }

    private int at(boolean vertical,int along,int across){
        int x=vertical?across:along,z=vertical?along:across;
        byte[] bytes=grid.get(new Cell(x>>4,z>>4));
        return bytes==null?0:bytes[(z&15)*16+(x&15)];
    }

    private void trace(boolean vertical,PreparedStatement seen,PreparedStatement save)throws SQLException {
        var strips=new ArrayList<Strip>();
        for(var entry:grid.entrySet()){
            Cell c=entry.getKey();
            for(int i=0;i<256;i++){
                int kind=entry.getValue()[i];
                if(kind!=4 && kind!=5)continue;
                int x=c.x*16+i%16,z=c.z*16+i/16;
                int a=vertical?z:x,w=vertical?x:z;
                int prev=at(vertical,a,w-1);
                if(prev==kind || (kind==5 && prev==6 && at(vertical,a,w-2)==5))continue;
                int end=w+1;
                while(end-w<=10){
                    int next=at(vertical,a,end);
                    if(next==kind)end++;
                    else if(kind==5 && next==6 && at(vertical,a,end+1)==5)end+=2;
                    else break;
                }
                if(end-w<=10)strips.add(new Strip(a,w+end,end-w,kind));
            }
        }
        strips.sort(Comparator.comparingInt(Strip::along).thenComparingInt(Strip::middle));
        Map<Integer,List<Strip>> rows=new HashMap<>();
        for(var s:strips)rows.computeIfAbsent(s.along,k->new ArrayList<>()).add(s);
        Set<Strip> used=new HashSet<>();
        for(var first:strips){
            if(!used.add(first))continue;
            var line=new ArrayList<Strip>();
            line.add(first);
            Strip last=first;
            while(true){
                Strip best=null;
                for(var s:rows.getOrDefault(last.along+1,List.of())){
                    int delta=Math.abs(s.middle-last.middle);
                    if(s.material!=last.material || used.contains(s) || delta>2 || Math.abs(s.width-last.width)>2)continue;
                    if(best==null || delta<Math.abs(best.middle-last.middle))best=s;
                }
                if(best==null)break;
                used.add(best);line.add(best);last=best;
            }
            if(line.size()<(first.material==5?11:2))continue;
            if(line.size()<=line.stream().mapToInt(Strip::width).max().orElse(0))continue;
            List<Cell> points=new ArrayList<>();
            for(int i=0;i<line.size();i++){
                var s=line.get(i);
                Cell from=point(vertical,2*s.along,s.middle);
                int mid=i+1<line.size()?line.get(i+1).middle:s.middle;
                Cell to=point(vertical,2*s.along+2,mid);
                String key=(vertical?"z":"x")+s.along+"/"+s.middle;
                seen.setString(1,key);
                boolean exists;
                try(var rs=seen.executeQuery()){exists=rs.next();}
                if(exists || points.size()>=1900){write(points,s.material);points.clear();}
                if(exists)continue;
                save.setString(1,key);save.executeUpdate();
                if(points.isEmpty())points.add(from);
                points.add(to);
            }
            write(points,first.material);
        }
    }
    private Cell point(boolean vertical,int a,int w){return vertical?new Cell(w,a):new Cell(a,w);}
    private void write(List<Cell> path,int material)throws SQLException {
        if(path.size()<2)return;
        var simple=new ArrayList<Cell>();
        for(var p:path){
            int n=simple.size();
            if(n>=2){
                Cell a=simple.get(n-2),d=simple.get(n-1);
                if((d.x-a.x)*(p.z-d.z)==(d.z-a.z)*(p.x-d.x))simple.remove(n-1);
            }
            simple.add(p);
        }
        long[] ids=new long[simple.size()];
        int[] coords=new int[2*ids.length];
        for(int i=0;i<ids.length;i++){
            Cell p=simple.get(i);
            int la=coords[2*i]=(int)Math.round(lat(p.z*.5)*1e7);
            int lo=coords[2*i+1]=(int)Math.round(lon(p.x*.5)*1e7);
            Long id=nodes.get(p);
            if(id==null){
                // Join an earlier survey at its exact, unedited endpoint across region or batch boundaries.
                if(i==0 || i==ids.length-1){
                    try(var q=b.transaction().prepareStatement("""
                        SELECT n.id,w.tags FROM nodes n JOIN way_nodes wn ON wn.node_id=n.id
                        JOIN ways w ON w.id=wn.way_id WHERE n.lat=? AND n.lon=? AND n.visible
                        AND w.visible AND n.version=1 AND w.version=1
                        """)){
                        q.setInt(1,la);q.setInt(2,lo);
                        try(var r=q.executeQuery()){
                            while(r.next()){
                                var tags=GeoDb.decTags(r.getString(2));
                                if("Minecraft".equals(tags.get("source")) && tags.containsKey("highway")){
                                    id=r.getLong(1);break;
                                }
                            }
                        }
                    }
                }
                if(id==null)id=b.node(la,lo,Map.of());
                nodes.put(p,id);
            }
            ids[i]=id;
        }
        b.way(ids,coords,Map.of("highway","unclassified","surface",material==4?"gravel":"paved","source","Minecraft"));
    }
}
