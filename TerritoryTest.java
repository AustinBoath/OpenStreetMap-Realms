package realms;

import java.nio.file.*;
import java.io.*;
import java.util.zip.*;
class TerritoryTest {
    static String fixture(String q)throws Exception{
        if(q.startsWith("rel(42)"))return """
          {"elements":[{"type":"relation","id":42,"bounds":{"minlat":0,"minlon":0,"maxlat":1,"maxlon":1},
          "tags":{"name":"Island","type":"boundary"},"members":[{"type":"way","ref":20,"role":"outer"}]}]}
          """;
        if(q.contains("0.00000000,0.00000000,1.00000000,1.00000000"))throw new TerritoryBackup.TooLarge("fixture");
        if(q.contains("area("))return """
          {"elements":[{"type":"node","id":10000000001,"lat":0.1,"lon":0.4},
          {"type":"way","id":20,"nodes":[10000000001,2],"tags":{"highway":"service"}}]}
          """;
        if(q.startsWith("node(id:2)"))return """
          {"elements":[{"type":"node","id":2,"lat":0.2,"lon":0.7}]}
          """;
        throw new AssertionError(q);
    }
    public static void main(String[] args)throws Exception{
        var pm=new PlanetManager(Files.createTempDirectory("backup"));
        var p=pm.create("Territory","SANDBOX","boss","secret");
        p.type="BACKUP_OGF_42";
        var d=pm.dir(p.id);
        try(var db=new GeoDb(d.resolve("db"));var c=db.conn()){
            var b=new TerritoryBackup(TerritoryTest::fixture,42,null,c);
            b.collect(p);
            if(b.chunks!=2)throw new AssertionError();
            b.save(db,1,p,d);
        }
        try(var in=new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(d.resolve("source.jsonl.gz")))))){
            if(in.lines().count()!=4)throw new AssertionError("Duplicate objects");
        }
        var zip=pm.backup(p.id,"original");
        try(var db=new GeoDb(d.resolve("db"))){
            if(db.get('r',42).members.getFirst().ref()!=20||db.wayIndex().size()!=1||db.get('w',20).nodes[0]!=10000000001L||
                db.get('n',2).lon!=7000000)throw new AssertionError("References");
        }
        if(args.length>0)System.out.println(Updater.latest(Files.readString(Path.of(args[0]))));
        System.out.println("Split, deduplication, archive and offline reopen passed");
    }
}
