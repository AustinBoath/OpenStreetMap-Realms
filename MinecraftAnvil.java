package realms;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import java.util.regex.Pattern;

/** Read-only Java Edition Overworld region reader. Coordinates come from the region index, verified against NBT. */
final class MinecraftAnvil {
    static final Pattern REGION=Pattern.compile("r[.](-?[0-9]{1,5})[.](-?[0-9]{1,5})[.]mca");
    private static final int LIMIT=16*1024*1024;
    record Surface(MinecraftWorld.Chunk chunk,int[] rgb){}
    static Path regions(Path world)throws IOException{
        for(String rel:List.of("dimensions/minecraft/overworld/region","region")){
            Path path=world.resolve(rel);
            if(Files.isDirectory(path))return path;
        }
        if(world.endsWith("region") && Files.isDirectory(world))return world;
        throw new IOException("Choose the Java world folder containing level.dat, or its Overworld region folder.");
    }
    static Surface read(RandomAccessFile file,Path folder,int index,int cx,int cz)throws IOException{
        if(index==0)return null;
        int sectors=index&255;
        long offset=(index>>>8)*4096L;
        if(offset<8192 || sectors==0 || offset+5>file.length())throw new IOException("Bad region offset");
        file.seek(offset);
        int size=file.readInt()-1,codec=file.readUnsignedByte();
        if(size<0||size>sectors*4096-5 || offset+5+size>file.length())throw new IOException("Bad sector size");
        byte[] bytes;
        if((codec&128)!=0){
            Path external=folder.resolve("c."+cx+"."+cz+".mcc");
            if(!Files.isRegularFile(external,LinkOption.NOFOLLOW_LINKS)||Files.size(external)>LIMIT)throw new IOException("Bad external chunk");
            bytes=Files.readAllBytes(external);
        }else{
            bytes=new byte[size];file.readFully(bytes);
        }
        var raw=new ByteArrayInputStream(bytes);
        try(InputStream decoded=switch(codec&127){
            case 1->new GZIPInputStream(raw);
            case 2->new InflaterInputStream(raw);
            case 3->raw;
            case 4->new net.jpountz.lz4.LZ4BlockInputStream(raw);
            default->throw new IOException("Unsupported region compression "+(codec&127));
        }){
            byte[] data=decoded.readNBytes(LIMIT+1);
            if(data.length>LIMIT)throw new IOException("Oversized chunk");
            return surface(new Nbt(data).root(),cx,cz);
        }
    }

    // Keep only fields needed for the surface. Skip inventories, entities, light and other data.
    private static final class Nbt{
        final DataInputStream in;
        int remaining=500000;
        Nbt(byte[] data){in=new DataInputStream(new ByteArrayInputStream(data));}
        Map<?,?> root()throws IOException{
            if(in.readUnsignedByte()!=10)throw new IOException("Expected NBT compound");
            in.readUTF();
            return (Map<?,?>)read(10,0,true);
        }
        int count()throws IOException{
            int n=in.readInt();
            if(n<0||n>LIMIT)throw new IOException("Invalid NBT length");
            return n;
        }
        Object read(int type,int depth,boolean keep)throws IOException{
            if(depth>64 || --remaining<0)throw new IOException("Excessive NBT structure");
            switch(type){
                case 1:return (int)in.readByte();
                case 2:in.skipNBytes(2);break;
                case 3:return in.readInt();
                case 4,6:in.skipNBytes(8);break;
                case 5:in.skipNBytes(4);break;
                case 7,11:in.skipNBytes((long)count()*(type==7?1:4));break;
                case 8:if(keep)return in.readUTF();in.skipNBytes(in.readUnsignedShort());break;
                case 9:{
                    int element=in.readUnsignedByte(),n=count();
                    if(n>remaining)throw new IOException("Oversized list");
                    List<Object> result=keep?new ArrayList<>():null;
                    for(int i=0;i<n;i++){
                        Object v=read(element,depth+1,keep);
                        if(keep)result.add(v);
                    }
                    return result;
                }
                case 10:{
                    Map<String,Object> map=keep?new HashMap<>():null;
                    for(int t;(t=in.readUnsignedByte())!=0;){
                        if(!keep){in.skipNBytes(in.readUnsignedShort());read(t,depth+1,false);continue;}
                        String key=in.readUTF();
                        boolean take=switch(key){
                            case "xPos","zPos","Status","sections","Y","block_states","biomes","data","palette","Name"->true;
                            default->false;
                        };
                        Object v=read(t,depth+1,take);
                        if(take)map.put(key,v);
                    }
                    return map;
                }
                case 12:{
                    int n=count();
                    if(!keep){in.skipNBytes(n*8L);break;}
                    if(n>4096)throw new IOException("Oversized palette data");
                    long[] words=new long[n];
                    for(int i=0;i<n;i++)words[i]=in.readLong();
                    return words;
                }
                default:throw new IOException("Unknown NBT tag");
            }
            return null;
        }
    }

    record Palette(String[] names,long[] words,int bits){
        static Palette parse(Object value,int minBits,int size)throws IOException{
            if(!(value instanceof Map<?,?> tag)||!(tag.get("palette") instanceof List<?> list)||list.isEmpty()||list.size()>size)
                throw new IOException("Missing palette");
            String[] names=new String[list.size()];
            for(int i=0;i<names.length;i++){
                Object item=list.get(i);
                if(item instanceof Map<?,?> m)item=m.get("Name");
                if(!(item instanceof String name))throw new IOException("Bad block name");
                names[i]=name.startsWith("minecraft:")?name.substring(10):name;
            }
            int bits=Math.max(minBits,32-Integer.numberOfLeadingZeros(names.length-1));
            long[] words=tag.get("data") instanceof long[] w?w:null;
            if(names.length>1 && (words==null || words.length!=(size+64/bits-1)/(64/bits)))throw new IOException("Bad packed array");
            return new Palette(names,words,bits);
        }
        String get(int index)throws IOException{
            if(names.length==1)return names[0];
            int per=64/bits;
            int id=(int)((words[index/per]>>>((index%per)*bits))&((1L<<bits)-1));
            if(id>=names.length)throw new IOException("Bad palette index");
            return names[id];
        }
    }

    static Surface surface(Map<?,?> tag,int cx,int cz)throws IOException{
        if(!Objects.equals(tag.get("xPos"),cx)||!Objects.equals(tag.get("zPos"),cz))throw new IOException("Wrong chunk coordinates");
        if(!Set.of("full","minecraft:full").contains(String.valueOf(tag.get("Status"))))return null;
        if(!(tag.get("sections") instanceof List<?> sections))throw new IOException("No sections");
        var sorted=new TreeMap<Integer,Map<?,?>>(Comparator.reverseOrder());
        for(var obj:sections)if(obj instanceof Map<?,?> s && s.get("Y") instanceof Integer y && s.containsKey("block_states"))sorted.put(y,s);
        if(sorted.isEmpty())throw new IOException("Missing block states");
        byte[] cells=new byte[256];int[] rgb=new int[256];int missing=256;
        for(var entry:sorted.entrySet()){
            var section=entry.getValue();
            Palette blocks=Palette.parse(section.get("block_states"),4,4096);
            if(blocks.names.length==1 && air(blocks.names[0]))continue;
            Palette biomes=section.containsKey("biomes")?Palette.parse(section.get("biomes"),1,64):null;
            for(int i=0;i<256;i++){
                if(rgb[i]!=0)continue;
                for(int y=15;y>=0;y--){
                    String name=blocks.get(y*256+i);
                    if(air(name))continue;
                    String biome=biomes==null?"":biomes.get((y/4)*16+(i/64)*4+(i%16)/4);
                    cells[i]=classify(name,biome);
                    if(cells[i]==5||cells[i]==6){
                        for(int below=y-1;below>=0;below--){
                            String under=blocks.get(below*256+i);
                            if(under.equals("water")){cells[i]=10;break;}
                            if(!air(under)&&!under.endsWith("slab")&&!under.contains("deepslate"))break;
                        }
                    }
                    rgb[i]=0xff000000|colour(name,cells[i]);
                    missing--;break;
                }
            }
            if(missing==0)break;
        }
        return new Surface(new MinecraftWorld.Chunk(cx+","+cz+".bin",cx,cz,cells),rgb);
    }
    static boolean air(String name){return name.equals("air")||name.equals("cave_air")||name.equals("void_air");}
    static byte classify(String name,String biome){
        return (byte)switch(name){
            case "water","bubble_column","kelp","kelp_plant","seagrass","tall_seagrass"->biome.endsWith("ocean")?3:biome.endsWith("river")?2:1;
            case "dirt_path"->4;
            case "sand","red_sand"->biome.endsWith("beach")?7:0;
            case "rail","powered_rail","detector_rail","activator_rail"->9;
            case "deepslate","cobbled_deepslate","cobbled_deepslate_slab","polished_deepslate_slab","deepslate_tile_slab","deepslate_brick_slab"->5;
            case "white_concrete","white_wool","diorite","polished_diorite","quartz_block"->6;
            default->name.endsWith("_planks")||name.endsWith("_stairs")||name.equals("bricks")||name.equals("brick_slab")?8:0;
        };
    }
    private static int colour(String name,int cell){
        if(cell!=0)return switch(cell){case 1,2->0x498fd1;case 3->0x3278bf;case 4->0xc5a471;case 5,10->0x434551;case 7->0xe5d69c;case 8->0xb78959;case 9->0x736857;default->0xf8f6ec;};
        if(name.contains("leaves"))return 0x42773d;
        if(name.contains("snow")||name.contains("ice"))return 0xe6f5fe;
        if(name.contains("sand"))return 0xe5d69c;
        if(name.contains("grass")||name.contains("moss"))return 0x89b956;
        if(name.contains("planks")||name.endsWith("_log"))return 0xb78959;
        if(name.contains("dirt")||name.contains("mud"))return 0x956745;
        if(name.contains("lava"))return 0xf27b24;
        return 0x989795;
    }
}
