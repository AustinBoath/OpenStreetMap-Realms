package realms;

import java.nio.file.*;
import java.util.*;

public class ConceptTest {
    static final String BOX="138.64,-34.937,138.642,-34.935";
    static final String SAMPLE="""
        {"elements":[
        {"type":"node","id":81,"lat":-34.936,"lon":138.641},
        {"type":"node","id":82,"lat":-34.9357,"lon":138.641},
        {"type":"node","id":83,"lat":-34.936,"lon":138.6412,"tags":{"amenity":"bench"}},
        {"type":"way","id":81,"nodes":[81,82],"tags":{"name":"Portrush Road","highway":"primary"}},
        {"type":"relation","id":81,"members":[{"type":"way","ref":81,"role":""}],"tags":{"type":"route","route":"road"}},
        {"type":"count","tags":{"total":"5"}}]}
        """;
    static void check(boolean ok) { if(!ok) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        if(args.length>0) {
            PlanetManager pm=new PlanetManager(Path.of(args[0]));
            PlanetMeta p=pm.create("Adelaide","concept","admin","1234");
            check(pm.list().get(0).concept() && p.isOceanWorld());
            p.port=21934;
            var rt=new PlanetRuntime(p,pm.dir(p.id),new ConceptImport(q->SAMPLE));
            rt.start();
            Runtime.getRuntime().addShutdownHook(new Thread(rt::close));
            Thread.sleep(Long.MAX_VALUE);
            return;
        }
        var calls=new ArrayList<String>();
        var recovered=ConceptOverpass.fetch("test",(host,q)->{
            calls.add(host);
            if(calls.size()==1)throw new java.net.http.HttpTimeoutException("timeout");
            return SAMPLE;
        });
        check(calls.equals(ConceptOverpass.HOSTS) && recovered.size()==5);
        check(ConceptOverpass.fetch("test",(h,q)->h.equals(ConceptOverpass.HOSTS.getFirst())?"<html>Error</html>":SAMPLE).size()==5);
        try {
            ConceptOverpass.fetch("test",(h,q)->{throw new java.io.IOException("HTTP 503");});
            throw new AssertionError();
        } catch(ConceptOverpass.Unavailable e){check(e.getMessage().contains("HTTP 503") && e.getMessage().contains("private.coffee"));}
        calls.clear();
        try {
            ConceptOverpass.fetch("test",(h,q)->{calls.add(h);throw new TerritoryBackup.TooLarge("size");});
            throw new AssertionError();
        } catch(TerritoryBackup.TooLarge expected){check(calls.size()==1);}
        var dir=Files.createTempDirectory("concept");
        var service=new ConceptImport(q->{
            check(q.startsWith("nwr(-34.93700000,138.64000000,-34.93500000,138.64200000)") && q.contains(">>;"));
            return SAMPLE;
        });
        try(var db=new GeoDb(dir)) {
            check(service.run(db,1,"0,0,1,1").status()==413);
            check(service.run(db,1,"0,0,NaN,1").status()==400);
            check(new ConceptImport(q->{throw new java.io.IOException();}).run(db,1,BOX).status()==502);
            for(String bad:List.of(SAMPLE.replace("[81,82]","[81,84]"),SAMPLE.replace("-34.936","-134.936"),SAMPLE.replace("5\"","6\"")))
                check(new ConceptImport(q->bad).run(db,1,BOX).status()==502);
            check(service.run(db,1,BOX).body().get("added").equals(5));
            check(db.get('r',1).members.get(0).ref()==1 && db.get('w',1).nodes[1]==2);
            long cs=db.createChangeset(1,Map.of());
            String edit="<modify><way id='1' version='1'><nd ref='1'/><nd ref='2'/><tag k='name' v='Local Road'/></way></modify>";
            db.upload(cs,1,"<osmChange><create><way id='-1'><nd ref='1'/><nd ref='2'/><tag k='highway' v='proposed'/><tag k='proposed' v='motorway'/><tag k='tunnel' v='yes'/></way></create>"+edit+"<delete><node id='3' version='1'/></delete></osmChange>");
            try { db.upload(cs,1,"<osmChange>"+edit+"</osmChange>"); throw new AssertionError(); }
            catch(ApiError expected) { check(expected.status==409); }
            db.closeChangeset(cs,1);
            String conflict=SAMPLE.replace("\"way\",\"id\":81,\"nodes\":[81,82]","\"way\",\"id\":99,\"nodes\":[81,83]").replace("\"ref\":81","\"ref\":99");
            check(new ConceptImport(q->conflict).run(db,1,BOX).status()==409);
        }
        try(var db=new GeoDb(dir)) {
            check(service.run(db,1,BOX).body().get("added").equals(0));
            check(!db.get('n',3).visible && db.get('w',1).tags.get("name").equals("Local Road"));
            check("yes".equals(db.get('w',2).tags.get("tunnel")));
            try(var c=db.conn();var rs=c.createStatement().executeQuery("SELECT snapshot FROM concept_sources WHERE kind='w'")) {
                check(rs.next() && rs.getString(1).contains("Portrush Road") && !rs.next());
            }
        }
        System.out.println("Concept import, local edits, conflict rollback and reopen passed");
    }
}
