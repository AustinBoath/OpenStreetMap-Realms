package realms;

import java.nio.ByteBuffer;
import java.sql.*;
import java.util.*;
import static realms.MinecraftWorld.*;

/** Trace only the land side of each shore. X points east and Z points south. */
final class MinecraftWater {
    record Point(int x,int z) {
        Point step(int d){return switch(d){
            case 0 -> new Point(x+1,z);
            case 1 -> new Point(x,z+1);
            case 2 -> new Point(x-1,z);
            default -> new Point(x,z-1);
        };}
    }
    private static final int SIZE=512, STRIDE=SIZE+2;
    private final GeoDb.Bulk b;
    private final Connection c;
    private final Map<Point,Long> nodes=new HashMap<>();
    private final Map<UUID,Long> existing=new HashMap<>();
    private final Map<Point,Integer> edges=new LinkedHashMap<>();
    private final Set<Point> incoming=new HashSet<>();
    private final Point region;

    private MinecraftWater(GeoDb.Bulk b,Point region){
        this.b=b;this.c=b.transaction();this.region=region;
    }

    static void upgrade(GeoDb db,long owner)throws Exception{
        upgrade(db,owner,s->{});
    }

    static void upgrade(GeoDb db,long owner,java.util.function.Consumer<MinecraftUpgrade.Step> progress)throws Exception{
        synchronized(db.writeLock){
            if("1".equals(db.getMeta("mc.shore","")))return;
            db.bulkLoad(owner,"Minecraft • coastline upgrade",true,b->{
                Connection c=b.transaction();
                var regions=new LinkedHashSet<Point>();
                try(var s=c.createStatement();var rows=s.executeQuery("SELECT filename FROM mc_chunks")){
                    while(rows.next()){
                        var m=CHUNK.matcher(rows.getString(1));
                        if(!m.matches())throw new SQLException("Invalid survey filename");
                        regions.add(new Point(Integer.parseInt(m.group(1))>>5,Integer.parseInt(m.group(2))>>5));
                    }
                }
                if(!regions.isEmpty()){
                    // Only the two historical importers own disposable water features.
                    progress.accept(new MinecraftUpgrade.Step("Finding old water features…",0,0));
                    var old=new ArrayList<Long>();
                    try(var s=c.createStatement();var rows=s.executeQuery("""
                        SELECT w.id,w.tags,cs.tags FROM ways w JOIN changesets cs ON cs.id=w.changeset
                        WHERE w.visible AND w.version=1
                        """)){
                        while(rows.next()){
                            var tags=GeoDb.decTags(rows.getString(2));
                            if(!"Minecraft".equals(tags.get("source")) ||
                               !("water".equals(tags.get("natural")) || GeoDb.isCoast(tags)))continue;
                            String comment=GeoDb.decTags(rows.getString(3)).get("comment");
                            if("Minecraft • Overworld survey".equals(comment) ||
                               "Minecraft • JourneyMap surface survey".equals(comment))old.add(rows.getLong(1));
                        }
                    }
                    progress.accept(new MinecraftUpgrade.Step("Removing old water polygons…",0,0));
                    remove(c,old);
                    int index=0;
                    for(var region:regions){
                        progress.accept(new MinecraftUpgrade.Step("Drawing coastlines • Region "+(index+1)+" of "+regions.size(),index,regions.size()));
                        new MinecraftWater(b,region).draw();
                        index++;
                    }
                    progress.accept(new MinecraftUpgrade.Step("Saving coastlines…",index,index));
                }
                try(var s=c.createStatement()){s.executeUpdate("MERGE INTO meta(k,v) KEY(k) VALUES('mc.shore','1'),('mc.simplified','1')");}
            });
        }
    }

    static void simplifyExisting(GeoDb db,long owner)throws Exception{
        if("1".equals(db.getMeta("mc.simplified","")))return;
        db.bulkLoad(owner,"Minecraft • shoreline simplification",true,b->{
            List<Point> regions=new ArrayList<>();
            try(var s=b.transaction().createStatement();var rs=s.executeQuery("SELECT DISTINCT rx,rz FROM mc_coasts ORDER BY rx,rz")){
                while(rs.next())regions.add(new Point(rs.getInt(1),rs.getInt(2)));
            }
            for(var region:regions)new MinecraftWater(b,region).draw();
            try(var s=b.transaction().createStatement()){s.executeUpdate("MERGE INTO meta(k,v) KEY(k) VALUES('mc.simplified','1')");}
        });
    }
    static void update(GeoDb.Bulk b,List<Chunk> fresh)throws SQLException{
        var regions=new LinkedHashSet<Point>();
        for(var chunk:fresh){
            // Water was already the default. Only new land can change a neighbour.
            int x=chunk.x(),z=chunk.z();
            if(allWater(chunk))continue;
            regions.add(new Point(x>>5,z>>5));
            if((x&31)==0)regions.add(new Point((x>>5)-1,z>>5));
            if((x&31)==31)regions.add(new Point((x>>5)+1,z>>5));
            if((z&31)==0)regions.add(new Point(x>>5,(z>>5)-1));
            if((z&31)==31)regions.add(new Point(x>>5,(z>>5)+1));
        }
        for(var region:regions)new MinecraftWater(b,region).draw();
    }

    static boolean allWater(Chunk chunk){
        for(byte v:chunk.cells())if(land(v))return false;
        return true;
    }

    private static boolean land(byte cell){return cell==0 || cell>3;}

    // Dispose of unedited survey output only. Keep shared, edited and relation-owned elements.
    static void remove(Connection c,Collection<Long> ids)throws SQLException{
        if(ids.isEmpty())return;
        var list=new ArrayList<>(ids);
        try(var ways=c.prepareStatement("""
                SELECT DISTINCT wn.node_id FROM way_nodes wn WHERE wn.way_id=ANY(?)
                """);
            var protect=c.prepareStatement("""
                SELECT w.id FROM ways w WHERE w.id=ANY(?) AND (w.version<>1 OR
                EXISTS(SELECT 1 FROM rel_members WHERE mtype='w' AND ref=w.id) OR
                EXISTS(SELECT 1 FROM way_nodes wn JOIN nodes n ON wn.node_id=n.id
                       WHERE wn.way_id=w.id AND n.version<>1))
                """);
            var orphan=c.prepareStatement("""
                SELECT id FROM nodes n WHERE id=ANY(?) AND version=1 AND tags=''
                AND NOT EXISTS(SELECT 1 FROM way_nodes WHERE node_id=n.id)
                AND NOT EXISTS(SELECT 1 FROM rel_members WHERE mtype='n' AND ref=n.id)
                """)){
            for(int i=0;i<list.size();i+=512){
                var batch=new HashSet<>(list.subList(i,Math.min(i+512,list.size())));
                protect.setObject(1,batch.toArray(Long[]::new));
                try(var rs=protect.executeQuery()){while(rs.next())batch.remove(rs.getLong(1));}
                if(batch.isEmpty())continue;
                Long[] drop=batch.toArray(Long[]::new);
                ways.setObject(1,drop);
                var candidates=new ArrayList<Long>();
                try(var rs=ways.executeQuery()){while(rs.next())candidates.add(rs.getLong(1));}
                for(String key:List.of("mc_coasts WHERE way_id","way_nodes WHERE way_id","way_hist WHERE id","ways WHERE id"))
                    delete(c,key,drop);
                orphan.setObject(1,candidates.toArray(Long[]::new));
                var free=new ArrayList<Long>();
                try(var rs=orphan.executeQuery()){while(rs.next())free.add(rs.getLong(1));}
                for(String key:List.of("node_hist WHERE id","nodes WHERE id"))delete(c,key,free.toArray(Long[]::new));
            }
        }
    }

    private static void delete(Connection c,String key,Long[] ids)throws SQLException{
        if(ids.length==0)return;
        try(var p=c.prepareStatement("DELETE FROM "+key+"=ANY(?)")){
            p.setObject(1,ids);p.executeUpdate();
        }
    }

    private void draw()throws SQLException{
        try(var q=c.prepareStatement("SELECT shape,way_id FROM mc_coasts WHERE rx=? AND rz=?")){
            q.setInt(1,region.x);q.setInt(2,region.z);
            try(var rs=q.executeQuery()){while(rs.next())existing.put((UUID)rs.getObject(1),rs.getLong(2));}
        }
        int ox=region.x*SIZE,oz=region.z*SIZE;
        boolean[] grid=new boolean[STRIDE*STRIDE];
        // One block of context prevents artificial lines on region boundaries.
        var names=new String[34*34];
        int n=0;
        for(int z=-1;z<=32;z++)for(int x=-1;x<=32;x++)
            names[n++]=(region.x*32+x)+","+(region.z*32+z)+".bin";
        try(var q=c.prepareStatement("SELECT filename,cells FROM mc_chunks WHERE filename=ANY(?)")){
            q.setObject(1,names);
            try(var rs=q.executeQuery()){
                while(rs.next()){
                    var m=CHUNK.matcher(rs.getString(1));m.matches();
                    int x=Integer.parseInt(m.group(1))*16-ox,z=Integer.parseInt(m.group(2))*16-oz;
                    byte[] cells=rs.getBytes(2);
                    if(cells==null || cells.length!=256)throw new SQLException("Incomplete Minecraft survey");
                    for(int j=Math.max(0,-1-z);j<16 && z+j<=SIZE;j++)
                        for(int i=Math.max(0,-1-x);i<16 && x+i<=SIZE;i++)
                            grid[(z+j+1)*STRIDE+x+i+1]=land(cells[j*16+i]);
                }
            }
        }
        for(int j=0;j<SIZE;j++)for(int i=0;i<SIZE;i++){
            int k=(j+1)*STRIDE+i+1;
            if(!grid[k])continue;
            int x=ox+i,z=oz+j;
            if(!grid[k-STRIDE])edge(x+1,z,2);
            if(!grid[k-1])edge(x,z,1);
            if(!grid[k+STRIDE])edge(x,z+1,0);
            if(!grid[k+1])edge(x+1,z+1,3);
        }
        // Open chains first, then islands and interior holes.
        for(var p:edges.keySet())if(!incoming.contains(p))trace(p);
        for(var p:edges.keySet())trace(p);
        b.flush();
        remove(c,existing.values());
    }

    private void edge(int x,int z,int d){
        Point p=new Point(x,z);
        edges.merge(p,1<<d,(a,b)->a|b);
        incoming.add(p.step(d));
    }

    private void trace(Point start)throws SQLException{
        while(edges.get(start)!=0){
            var line=new ArrayList<Point>();
            Point p=start;
            int last=-1;
            do{
                int mask=edges.getOrDefault(p,0);
                if(mask==0)break;
                // At diagonal contacts turn left to stay on the same land cell.
                int left=(last+3)&3;
                int d=last>=0 && (mask&(1<<left))!=0?left:Integer.numberOfTrailingZeros(mask);
                if(d!=last)line.add(p);
                edges.put(p,mask^(1<<d));
                p=p.step(d);last=d;
            }while(!p.equals(start));
            if(p.equals(start) && line.size()>2){
                Point a=line.getLast(),q=line.get(1);
                if(a.x==p.x && p.x==q.x || a.z==p.z && p.z==q.z){
                    line.removeFirst();p=line.getFirst();
                }
            }
            line.add(p);
            // Drop a single enclosed water pixel, preserving islands and open survey edges.
            if(line.size()==5&&line.getFirst().equals(line.getLast())){
                long twice=0;
                for(int i=1;i<line.size();i++){
                    Point a=line.get(i-1),d=line.get(i);twice+=(long)a.x*d.z-(long)a.z*d.x;
                }
                if(twice==2)continue;
            }
            if(line.size()>12){
                var simple=RoadGraph.simplify(line.stream().map(q->new RoadGraph.P(q.x,q.z)).toList(),.82);
                line=new ArrayList<>(simple.stream().map(q->new Point(q.x(),q.z())).toList());
            }
            for(int i=0;i<line.size()-1;i+=GeoDb.MAX_WAY_NODES-1)
                way(line.subList(i,Math.min(i+GeoDb.MAX_WAY_NODES,line.size())));
        }
    }

    private void way(List<Point> points)throws SQLException{
        var bytes=ByteBuffer.allocate(points.size()*8);
        for(var p:points)bytes.putInt(p.x).putInt(p.z);
        UUID shape=UUID.nameUUIDFromBytes(bytes.array());
        if(existing.remove(shape)!=null)return; // retain stable IDs and edits
        long[] ids=new long[points.size()];
        int[] coords=new int[2*ids.length];
        for(int i=0;i<ids.length;i++){
            Point p=points.get(i);
            int la=coords[2*i]=(int)Math.round(lat(p.z)*1e7);
            int lo=coords[2*i+1]=(int)Math.round(lon(p.x)*1e7);
            Long id=nodes.get(p);
            if(id==null && ((p.x&511)==0 || (p.z&511)==0)){
                try(var q=c.prepareStatement("""
                    SELECT n.id FROM nodes n JOIN way_nodes wn ON wn.node_id=n.id
                    JOIN mc_coasts mc ON mc.way_id=wn.way_id
                    WHERE n.lat=? AND n.lon=? AND n.visible AND n.version=1 LIMIT 1
                    """)){
                    q.setInt(1,la);q.setInt(2,lo);
                    try(var rs=q.executeQuery()){if(rs.next())id=rs.getLong(1);}
                }
            }
            if(id==null)id=b.node(la,lo,Map.of());
            nodes.put(p,id);ids[i]=id;
        }
        long id=b.way(ids,coords,Map.of("natural","coastline","source","Minecraft"));
        try(var save=c.prepareStatement("INSERT INTO mc_coasts VALUES(?,?,?,?)")){
            save.setLong(1,id);save.setInt(2,region.x);save.setInt(3,region.z);save.setObject(4,shape);save.executeUpdate();
        }
    }
}
