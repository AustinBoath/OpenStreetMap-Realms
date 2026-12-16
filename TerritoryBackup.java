package realms;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;

/** Read-only, sequential Overpass snapshots. The staging table deduplicates on disk. */
final class TerritoryBackup {
    static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    static class TooLarge extends IOException { TooLarge(String reason){super(reason);} }
    static String query(String source,String q)throws Exception{
        String host=switch(source){case "OGF"->"overpass.opengeofiction.net";case "OSM"->"overpass-api.de";default->throw new IOException("Unknown provider");};
        String data=URLEncoder.encode("[out:json][timeout:90];"+q,StandardCharsets.UTF_8);
        var request=HttpRequest.newBuilder(URI.create("https://"+host+"/api/interpreter?data="+data))
            .header("User-Agent","OpenStreetMap-Realms/1.4 (+https://github.com/AustinBoath/OpenStreetMap-Realms)")
            .timeout(Duration.ofSeconds(130)).build();
        for(int retry=0;retry<4;retry++){
            var response=HTTP.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(var in=response.body()){
                int code=response.statusCode();
                if(code==429||code==503){
                    if(retry==3)throw new IOException("Service busy. Please try again later.");
                    Thread.sleep(1000*Math.max(10L<<retry,response.headers().firstValueAsLong("Retry-After").orElse(0)));
                    continue;
                }
                if(code==413||code==504||code==414)throw new TooLarge("Overpass request too large");
                if(code!=200)throw new IOException("Overpass HTTP "+code);
                byte[] bytes=in.readNBytes(16*1024*1024);
                if(bytes.length==16*1024*1024)throw new TooLarge("Response exceeds 16 MiB");
                String json=new String(bytes,StandardCharsets.UTF_8);
                if(json.contains("\"remark\"")){
                    Object remark=Json.parseObject(json).get("remark");
                    if(remark!=null){
                        if(remark.toString().matches("(?is).*(timed out|timeout|memory|too large).*"))throw new TooLarge(remark.toString());
                        throw new IOException(remark.toString());
                    }
                }
                return json;
            }
        }
        throw new IOException("No response");
    }
    @FunctionalInterface interface Source { String fetch(String query)throws Exception; }
    final Source source;
    final long id;
    final EarthImporter.Progress progress;
    final Connection c;
    int chunks;
    TerritoryBackup(Source source,long id,EarthImporter.Progress progress,Connection c){
        this.source=source;this.id=id;this.progress=progress;this.c=c;
    }
    static double num(Map<?,?> m,String key){return ((Number)m.get(key)).doubleValue();}
    @SuppressWarnings("unchecked")
    List<Map<String,Object>> fetch(String q)throws Exception{
        Map<String,Object> data=Json.parseObject(source.fetch(q));
        if(data.containsKey("remark")||!(data.get("elements") instanceof List))throw new IOException("Incomplete Overpass response");
        return (List<Map<String,Object>>)data.get("elements");
    }
    void stage(List<Map<String,Object>> elements)throws Exception{
        try(var save=c.prepareStatement("MERGE INTO incoming(kind,id,payload) KEY(kind,id) VALUES(?,?,?)");
            var ref=c.prepareStatement("MERGE INTO needed(kind,id) KEY(kind,id) VALUES(?,?)")){
            int i=0;
            for(var e:elements){
                save.setString(1,e.get("type").toString());save.setLong(2,((Number)e.get("id")).longValue());
                save.setString(3,Json.compact(e));save.addBatch();
                for(Object item:(List<?>)e.getOrDefault("nodes",List.of())){
                    ref.setString(1,"node");ref.setLong(2,((Number)item).longValue());ref.addBatch();
                }
                for(Object item:(List<?>)e.getOrDefault("members",List.of())){
                    Map<?,?> m=(Map<?,?>)item;
                    ref.setString(1,m.get("type").toString());ref.setLong(2,((Number)m.get("ref")).longValue());ref.addBatch();
                }
                if(++i%500==0){save.executeBatch();ref.executeBatch();}
            }
            save.executeBatch();ref.executeBatch();c.commit();
        }
    }
    void region(double s,double w,double n,double e,int depth)throws Exception{
        if(depth>24)throw new IOException("Even the smallest area failed. Backup incomplete.");
        if((n-s)*(e-w)<=1){
            try{
                String box=String.format(Locale.ROOT,"%.8f,%.8f,%.8f,%.8f",s,w,n,e);
                stage(fetch("area("+(3600000000L+id)+")->.a;nwr(area.a)("+box+");out meta;"));
                chunks++;
                if(progress!=null)progress.step(40,"Downloaded "+chunks+" sections");
                return;
            }catch(TooLarge|HttpTimeoutException ex){ /* bisect the longest axis */ }
        }
        if(n-s>e-w){
            double mid=(n+s)/2;region(s,w,mid,e,depth+1);region(mid,w,n,e,depth+1);
        }else{
            double mid=(e+w)/2;region(s,w,n,mid,depth+1);region(s,mid,n,e,depth+1);
        }
    }
    void dependencies(String kind,List<String> ids)throws Exception{
        try{
            var rows=fetch(kind+"(id:"+String.join(",",ids)+");out meta;");
            if(rows.size()!=ids.size())throw new IOException("Missing "+kind+" dependencies. No complete snapshot could be created.");
            stage(rows);
        }catch(TooLarge|HttpTimeoutException e){
            if(ids.size()==1)throw e;
            int mid=ids.size()/2;
            dependencies(kind,ids.subList(0,mid));dependencies(kind,ids.subList(mid,ids.size()));
        }
    }
    void collect(PlanetMeta p)throws Exception{
        c.setAutoCommit(false);
        try(var stmt=c.createStatement()){
            stmt.execute("CREATE TABLE incoming(kind VARCHAR,id BIGINT,payload VARCHAR,PRIMARY KEY(kind,id))");
            stmt.execute("CREATE TABLE needed(kind VARCHAR,id BIGINT,PRIMARY KEY(kind,id))");
            var boundary=fetch("rel("+id+");out meta bb;");
            if(boundary.size()!=1)throw new IOException("Boundary not found");
            var bounds=(Map<?,?>)boundary.getFirst().get("bounds");
            double s=num(bounds,"minlat"),w=num(bounds,"minlon"),n=num(bounds,"maxlat"),e=num(bounds,"maxlon");
            if(w>=e||n<=s)throw new IOException("Invalid or date-line crossing boundary");
            p.lat=(n+s)/2;p.lon=(e+w)/2;
            p.zoom=Math.clamp((int)(Math.log(500/Math.max(n-s,e-w))/Math.log(2)),1,17);
            region(s,w,n,e,0);
            try(var r=stmt.executeQuery("SELECT 1 FROM incoming WHERE kind='node' LIMIT 1")){
                if(!r.next())throw new IOException("No indexed data inside this area. Backup cancelled.");
            }
            stage(boundary);
            if(progress!=null)progress.step(65,"Checking complete ways and relation members");
            while(true){
                List<String> ids=new ArrayList<>();String kind=null;
                try(var rs=stmt.executeQuery("SELECT kind,id FROM needed n WHERE NOT EXISTS (SELECT 1 FROM incoming i WHERE i.kind=n.kind AND i.id=n.id) ORDER BY kind,id LIMIT 150")){
                    while(rs.next()){
                        if(kind==null)kind=rs.getString(1);
                        if(!kind.equals(rs.getString(1)))break;
                        ids.add(rs.getString(2));
                    }
                }
                if(ids.isEmpty())break;
                dependencies(kind,ids);
            }
        }
    }

    @SuppressWarnings("unchecked")
    static Elem element(Map<String,Object> row){
        Elem e=new Elem();e.id=((Number)row.get("id")).longValue();e.type=Elem.typeChar((String)row.get("type"));
        e.tags=(Map<String,String>)row.getOrDefault("tags",Map.of());
        if(e.type=='n'){e.lat=(int)Math.round(num(row,"lat")*1e7);e.lon=(int)Math.round(num(row,"lon")*1e7);}
        if(e.type=='w')e.nodes=((List<Number>)row.get("nodes")).stream().mapToLong(Number::longValue).toArray();
        if(e.type=='r')for(var member:(List<Map<String,Object>>)row.get("members"))
            e.members.add(new Elem.Member(Elem.typeChar((String)member.get("type")),((Number)member.get("ref")).longValue(),(String)member.get("role")));
        return e;
    }
    static void load(GeoDb db,long uid,PlanetMeta p,Path dir,EarthImporter.Progress progress)throws Exception{
        String[] parts=p.type.split("_");
        try(var c=db.conn()){
            TerritoryBackup b=new TerritoryBackup(q->{Thread.sleep(1200);return query(parts[1],q);},Long.parseLong(parts[2]),progress,c);
            b.collect(p);
            if(progress!=null)progress.step(85,"Saving local map and original source records");
            b.save(db,uid,p,dir);
        }
    }
    void save(GeoDb db,long uid,PlanetMeta p,Path dir)throws Exception{
        try(var writer=new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(dir.resolve("source.jsonl.gz"))),StandardCharsets.UTF_8));
            var stmt=c.createStatement()){
            db.bulkLoad(uid,"Territory snapshot "+p.type,b->{
                try(var rs=stmt.executeQuery("SELECT payload FROM incoming ORDER BY kind,id")){
                    while(rs.next()){
                        String json=rs.getString(1);
                        writer.write(json);writer.newLine();
                        b.original(element(Json.parseObject(json)));
                    }
                }
            });
            stmt.execute("DROP TABLE needed");stmt.execute("DROP TABLE incoming");
        }
        Files.writeString(dir.resolve("SOURCE.txt"),p.type+"\n"+Instant.now()+"\n© "+(p.type.contains("_OGF_")?"OpenGeoFiction":"OpenStreetMap")+" contributors · ODbL 1.0\nhttps://opendatacommons.org/licenses/odbl/1-0/\nCurrent objects only. Each JSON line preserves the source metadata.\n");
        p.save(dir);
    }
}
