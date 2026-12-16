package realms;

import java.sql.*;
import java.util.*;
import java.io.*;
import java.util.zip.GZIPOutputStream;
import java.nio.charset.StandardCharsets;

/** Read-only search and routing data from one active planet. */
final class MapTools {
    record Place(String title,String kind,double lat,double lon,String match) {}
    private long version=-1;
    private List<Place> places=List.of();

    private static void collect(Connection c,List<Place> list,String sql) throws SQLException {
        try(var st=c.createStatement(); var rs=st.executeQuery(sql)) {
            while(rs.next()){
                var t=GeoDb.decTags(rs.getString(1));
                String address=(t.getOrDefault("addr:housenumber","")+" "+t.getOrDefault("addr:street","")).trim();
                String title=t.getOrDefault("name",t.getOrDefault("name:en",address));
                if(title.isBlank()) continue;
                String kind=t.getOrDefault("place",t.getOrDefault("amenity",t.getOrDefault("highway",t.getOrDefault("boundary","place"))));
                String match=String.join(" ",title,address,t.getOrDefault("name:en",""),t.getOrDefault("alt_name",""),t.getOrDefault("addr:city","")).toLowerCase(Locale.ROOT);
                list.add(new Place(title,kind,rs.getDouble(2)/1e7,rs.getDouble(3)/1e7,match));
            }
        }
    }

    synchronized String search(GeoDb db,String term) throws SQLException {
        String q=term.trim().toLowerCase(Locale.ROOT);
        if(q.isEmpty() || q.length()>120)return "[]";
        long current=db.dataVersion.get();
        if(current!=version){
            List<Place> list=new ArrayList<>();
            try(var c=db.conn()){
                collect(c,list,"SELECT tags,lat,lon FROM nodes WHERE visible AND tags<>''");
                collect(c,list,"SELECT tags,(minlat+0.0+maxlat)/2,(minlon+0.0+maxlon)/2 FROM ways WHERE visible AND minlat IS NOT NULL AND tags<>''");
                collect(c,list,"SELECT r.tags,(MIN(w.minlat)+0.0+MAX(w.maxlat))/2,(MIN(w.minlon)+0.0+MAX(w.maxlon))/2 FROM relations r JOIN rel_members m ON m.rel_id=r.id AND m.mtype='w' JOIN ways w ON w.id=m.ref WHERE r.visible AND w.visible AND r.tags<>'' GROUP BY r.id,r.tags");
            }
            places=list; version=current;
        }
        List<Object> results=new ArrayList<>();
        for(int rank=0;rank<3;rank++)for(Place p:places){
            int pos=p.match.indexOf(q);
            if(pos<0 || (p.title.equalsIgnoreCase(q)?0:pos==0?1:2)!=rank)continue;
            results.add(List.of(p.title,p.kind,p.lat,p.lon));
            if(results.size()==20)return Json.compact(results);
        }
        return Json.compact(results);
    }

    // Fetch complete ways in the route corridor. Bound memory for very large backups.
    synchronized byte[] network(GeoDb db,String bbox) throws Exception {
        int[] box=new int[4];
        String[] parts=bbox.split(",");
        if(parts.length!=4) throw new ApiError(400,"Invalid bounds");
        for(int i=0;i<4;i++){
            double value;
            try {value=Double.parseDouble(parts[i]);} catch(Exception e){throw new ApiError(400,"Invalid coordinate");}
            if(!Double.isFinite(value)||Math.abs(value)>(i%2==0?180:90))throw new ApiError(400,"Invalid bounds");
            box[i]=(int)Math.round(value*1e7);
        }
        var bytes=new ByteArrayOutputStream();
        String sql="""
          SELECT w.id,w.tags,n.id,n.lat,n.lon FROM ways w
          JOIN way_nodes wn ON wn.way_id=w.id JOIN nodes n ON n.id=wn.node_id
          WHERE w.visible AND n.visible AND w.maxlon>=? AND w.maxlat>=? AND w.minlon<=? AND w.minlat<=?
            AND w.tags LIKE '%highway%'
          ORDER BY w.id,wn.seq LIMIT 300001
          """;
        try(var c=db.conn();var st=c.prepareStatement(sql);
            var out=new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(bytes),StandardCharsets.UTF_8))){
            for(int i=0;i<4;i++)st.setInt(i+1,box[i]);
            try(var rs=st.executeQuery()){
                out.write("[");
                long prev=-1;
                int count=0;
                while(rs.next()){
                    if(++count>300000)throw new ApiError(413,"Route area too large. Choose closer points.");
                    long id=rs.getLong(1);
                    if(id!=prev){
                        if(prev!=-1)out.write("],");
                        out.write("["+Json.compact(GeoDb.decTags(rs.getString(2))));
                        prev=id;
                    }
                    out.write(",["+rs.getLong(3)+","+rs.getInt(4)/1e7+","+rs.getInt(5)/1e7+"]");
                }
                out.write(prev==-1?"]":"]]");
            }
        }
        return bytes.toByteArray();
    }
}
