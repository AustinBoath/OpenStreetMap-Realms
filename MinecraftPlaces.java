package realms;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static realms.MinecraftWorld.R;

/** Publish only named places from this linked planet. No player coordinates leave Minecraft. */
final class MinecraftPlaces {
    private static int tier(Map<String,String> tags){
        if("administrative".equals(tags.get("boundary"))){
            int level=switch(tags.getOrDefault("admin_level","")){
                case "8" -> 0;
                case "4" -> 1;
                case "2" -> 2;
                default -> -1;
            };
            if(level>=0)return level;
        }
        return switch(tags.getOrDefault("place","")){
            case "city","town","village","hamlet" -> 0;
            case "state","province" -> 1;
            case "country" -> 2;
            default -> -1;
        };
    }

    private static String name(Map<String,String> tags){
        String s=tags.getOrDefault("name","").replaceAll("[\\p{Cntrl}§]","").strip();
        return s.length()>128?s.substring(0,128):s;
    }

    private static void point(DataOutputStream out,int lat,int lon)throws IOException{
        out.writeDouble(Math.toRadians(lon/1e7)*R);
        double phi=Math.toRadians(lat/1e7);
        out.writeDouble(-R*Math.log(Math.tan(Math.PI/4+phi/2)));
    }

    private static void area(DataOutputStream out,Map<String,String> tags,List<int[]> rings,Set<String> towns)throws IOException{
        if(rings.isEmpty())return;
        int tier=tier(tags);
        String name=name(tags);
        if(tier==0)towns.add(name);
        out.writeByte(tier);out.writeUTF(name);
        for(int[] ring:rings){
            out.writeInt(ring.length/2);
            for(int i=0;i<ring.length;i+=2)point(out,ring[i],ring[i+1]);
        }
        out.writeInt(0);
    }

    static void publish(GeoDb db,Path folder)throws Exception{
        var ways=new LinkedHashMap<Long,Map<String,String>>();
        var towns=new HashSet<String>();
        try(var c=db.conn();var s=c.createStatement();var rs=s.executeQuery(
            "SELECT id,tags FROM ways WHERE visible AND tags LIKE '%name\u0002%'")){
            while(rs.next()){
                var tags=GeoDb.decTags(rs.getString(2));
                if(tier(tags)>=0 && !name(tags).isEmpty())ways.put(rs.getLong(1),tags);
            }
        }
        var ids=new HashSet<>(ways.keySet());
        var relations=db.styleRelations().stream().filter(r->tier(r.tags())>=0 && !name(r.tags()).isEmpty()).toList();
        for(var r:relations)for(var m:r.members())ids.add(m.ref());
        var geo=db.wayGeometries(ids);
        Files.createDirectories(folder);
        Path target=folder.resolve(LocationIndex.FILE),tmp=Files.createTempFile(folder,"places-",".part");
        try{
            try(var out=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))){
                LocationIndex.header(out);
                for(var r:relations){
                    var outer=new ArrayList<int[]>();
                    var inner=new ArrayList<int[]>();
                    for(var m:r.members()){
                        int[] line=geo.get(m.ref());
                        if(line==null)continue;
                        if("inner".equals(m.role()))inner.add(line);
                        else if(m.role().isEmpty() || "outer".equals(m.role()))outer.add(line);
                    }
                    var rings=TileRenderer.assembleRings(outer);
                    if(rings.isEmpty())continue;
                    rings.addAll(TileRenderer.assembleRings(inner));
                    area(out,r.tags(),rings,towns);
                }
                for(var e:ways.entrySet()){
                    int[] a=geo.get(e.getKey());
                    if(a!=null && a.length>=8 && a[0]==a[a.length-2] && a[1]==a[a.length-1])
                        area(out,e.getValue(),List.of(a),towns);
                }
                try(var c=db.conn();var s=c.createStatement();var rs=s.executeQuery(
                    "SELECT lat,lon,tags FROM nodes WHERE visible AND tags LIKE '%place\u0002%'")){
                    while(rs.next()){
                        var t=GeoDb.decTags(rs.getString(3));
                        String n=name(t);
                        int radius=switch(t.getOrDefault("place","")){
                            case "city" -> 1024;case "town" -> 512;case "village" -> 256;case "hamlet" -> 128;default -> 0;
                        };
                        if(radius==0 || n.isEmpty() || towns.contains(n))continue;
                        out.writeByte(3);out.writeUTF(n);point(out,rs.getInt(1),rs.getInt(2));out.writeShort(radius);
                    }
                }
                out.writeByte(255);
            }
            if(!Files.isRegularFile(target,LinkOption.NOFOLLOW_LINKS) || Files.mismatch(tmp,target)!=-1)
                Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp);}
    }
}
