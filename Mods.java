package realms;

import java.awt.Color;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Declarative mod format 1. Packages never supply code, paths, URLs or HTML to the viewer. */
final class Mods {
    static Path root(){return Dirs.home().resolve("mods");}
    static final int LIMIT=4*1024*1024;
    static final String SAMPLE="""
        {
          "format": 1,
          "id": "my-sunrise",
          "name": "Sunrise Bay",
          "author": "Your name",
          "version": "1.0",
          "description": "A warm header, a rugged island and a survey marker.",
          "header": "#703E36",
          "country": {"area": 15000, "latitude": -35, "terrain": 3, "seed": 987},
          "color": "#D75B23",
          "overlay": {
            "type": "FeatureCollection",
            "features": [{
              "type": "Feature",
              "properties": {"name": "Survey point"},
              "geometry": {"type": "Point", "coordinates": [0, -35]}
            }]
          }
        }
        """;

    record Mod(String id,String name,String author,String version,String description,
               String header,String country,String color,Object overlay,String planet,Map<String,Object> data){
        Path path(){return root().resolve("mod-"+id+".json");}
        Path flag(){return root().resolve("mod-"+id+".enabled");}
        boolean enabled(){return Files.isRegularFile(flag());}
        void enable(boolean on)throws IOException{
            if(on)Files.writeString(flag(),"1");else Files.deleteIfExists(flag());
        }
        void install()throws IOException{
            Files.createDirectories(root());
            Path tmp=Files.createTempFile(root(),"import-",".tmp");
            try{
                Files.writeString(tmp,Json.compact(data));
                if(Files.size(tmp)>LIMIT)throw new IOException("Mod exceeds the installed size limit.");
                enable(false);
                Files.move(tmp,path(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
            }finally{Files.deleteIfExists(tmp);}
        }
        void remove()throws IOException{enable(false);Files.deleteIfExists(path());}
        @Override public String toString(){return (enabled()?"On     ":"Off    ")+name+"  ·  "+version;}
    }

    static void require(boolean condition,String reason){
        if(!condition)throw new IllegalArgumentException(reason);
    }
    static String str(Map<?,?> m,String key,String fallback){
        Object value=m.get(key);
        if(value==null&&fallback!=null)return fallback;
        require(value instanceof String s&&!s.isBlank()&&s.length()<=("description".equals(key)?500:80)
            &&!s.contains("<")&&!s.contains(">")&&s.chars().noneMatch(Character::isISOControl),"Invalid "+key);
        return (String)value;
    }
    static long number(Map<?,?> m,String key,long min,long max){
        Object v=m.get(key);
        require(v instanceof Long n&&n>=min&&n<=max,"Invalid "+key);
        return (Long)v;
    }
    static void coords(Object value,int depth){
        require(value instanceof List<?>,"Missing coordinates");
        List<?> a=(List<?>)value;
        if(depth>0){
            require(!a.isEmpty(),"Empty geometry");
            for(Object c:a)coords(c,depth-1);
        }else{
            require(a.size()==2&&a.get(0) instanceof Number x&&Math.abs(x.doubleValue())<=180
                &&a.get(1) instanceof Number y&&Math.abs(y.doubleValue())<=90,"Expected longitude and latitude");
        }
    }
    static void validateOverlay(Object value){
        require(value instanceof Map<?,?>,"Expected GeoJSON");
        Map<?,?> overlay=(Map<?,?>)value;
        require("FeatureCollection".equals(overlay.get("type"))&&overlay.get("features") instanceof List<?>,"Expected a GeoJSON FeatureCollection");
        for(Object obj:(List<?>)overlay.get("features")){
            require(obj instanceof Map<?,?> f&&"Feature".equals(f.get("type"))&&f.get("geometry") instanceof Map<?,?>,"Invalid feature");
            Map<?,?> feature=(Map<?,?>)obj;
            Map<?,?> g=(Map<?,?>)feature.get("geometry");
            int depth=switch(String.valueOf(g.get("type"))){
                case "Point"->0;case "MultiPoint","LineString"->1;
                case "Polygon","MultiLineString"->2;case "MultiPolygon"->3;
                default->throw new IllegalArgumentException("Unsupported geometry");
            };
            coords(g.get("coordinates"),depth);
            if(feature.get("properties") instanceof Map<?,?> props)str(props,"name","");
        }
    }
    static Mod parse(Map<String,Object> m){
        number(m,"format",1,1);
        for(String k:m.keySet())require(Set.of("id","name","version","format","author","description","country","header","color","overlay","planet").contains(k),"Unknown mod field");
        String id=str(m,"id",null);
        require(id.matches("[a-z0-9][a-z0-9-]{0,47}"),"Use lowercase letters, digits and hyphens for id");
        String header=str(m,"header",""),color=str(m,"color","#d75b23");
        require(color.matches("#[a-fA-F0-9]{6}")&&(header.isEmpty()||header.matches("#[a-fA-F0-9]{6}")),"Use #RRGGBB colours");
        String preset="";
        if(m.get("country") instanceof Map<?,?> c){
            preset="RANDOM_COUNTRY_"+number(c,"area",10,268000)+"_"+number(c,"latitude",-65,65)+"_"
                +number(c,"terrain",0,3)+"_"+number(c,"seed",Long.MIN_VALUE,Long.MAX_VALUE);
        }
        if(m.containsKey("overlay"))validateOverlay(m.get("overlay"));
        require(!header.isEmpty()||!preset.isEmpty()||m.containsKey("overlay"),"Include a header, country or overlay");
        return new Mod(id,str(m,"name",null),str(m,"author",null),str(m,"version",null),str(m,"description",""),
            header,preset,color,m.get("overlay"),str(m,"planet",""),m);
    }

    static Mod read(Path file)throws IOException{
        require(Files.size(file)<=LIMIT,"Maximum mod size is 4 MiB");
        try(InputStream input=Files.newInputStream(file)){
            byte[] bytes;
            if(file.toString().toLowerCase(Locale.ROOT).endsWith(".zip")){
                try(var zip=new ZipInputStream(input)){
                    ZipEntry entry=zip.getNextEntry();
                    require(entry!=null&&entry.getName().equals("mod.json"),"ZIP must contain only mod.json at its root");
                    bytes=zip.readNBytes(LIMIT+1);
                    require(bytes.length<=LIMIT&&zip.getNextEntry()==null,"Only mod.json up to 4 MiB is allowed");
                }
            }else bytes=input.readNBytes(LIMIT+1);
            require(bytes.length<=LIMIT,"Maximum mod size is 4 MiB");
            return parse(Json.parseObject(new String(bytes,StandardCharsets.UTF_8)));
        }catch(StackOverflowError|IndexOutOfBoundsException|ClassCastException|NullPointerException ex){
            throw new IOException("Invalid or deeply nested mod JSON");
        }
    }
    static List<Mod> list(){
        List<Mod> mods=new ArrayList<>();
        if(!Files.isDirectory(root()))return mods;
        try(var files=Files.newDirectoryStream(root(),"mod-*.json")){
            for(Path file:files)try{
                Mod mod=read(file);
                if(file.equals(mod.path()))mods.add(mod);
            }catch(Exception e){System.err.println("Skipped invalid mod "+file);}
        }catch(IOException e){System.err.println(e);}
        mods.sort(Comparator.comparing(Mod::id));
        return mods;
    }
    static Color header(){
        return list().stream().filter(m->m.enabled()&&!m.header.isEmpty()).map(m->Color.decode(m.header))
            .findFirst().orElse(new Color(30,72,61));
    }
    static String layers(String planet){
        List<Object> layers=new ArrayList<>();
        for(Mod m:list())if(m.enabled()&&m.overlay!=null&&(m.planet.isEmpty()||planet.equals(m.planet))){
            layers.add(Map.of("name",m.name,"color",m.color,"overlay",m.overlay));
        }
        return Json.compact(layers);
    }
}
