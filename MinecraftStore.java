package realms;

import java.util.*;
import org.h2.mvstore.*;

/** H2 2.2.220 can leave inconsistent free-page counts after a large import.
 * Reconcile only that counter in memory on a read-only source. H2 traverses
 * the reachable pages to build a new file with its own allocation metadata.
 */
final class MinecraftStore extends SingleFileStore {
    private boolean reading;
    private boolean opened;
    @Override public void close(){if(opened)super.close();}
    MinecraftStore(){super(new HashMap<>());}
    @Override public SingleFileStore open(String file,boolean readOnly){
        MinecraftStore store=new MinecraftStore();
        store.reading=readOnly;
        store.opened=true;
        store.open(file,readOnly,(char[])null);
        return store;
    }
    @Override public SFChunk createChunk(String header){
        return super.createChunk(reading?reconcile(header):header);
    }
    static String reconcile(String header){
        if(!header.contains("occupancy:"))return header;
        var values=DataUtils.parseMap(header);
        int pages=Integer.parseInt(values.get("pages"),16);
        var retired=BitSet.valueOf(HexFormat.of().parseHex(values.get("occupancy")));
        int live=pages-retired.cardinality();
        if(live>0 && retired.length()<=pages && live!=Integer.parseInt(values.getOrDefault("livePages",values.get("pages")),16)){
            return header.replaceFirst(",livePages:[0-9a-f]+(?=,|$)","")+",livePages:"+Integer.toHexString(live);
        }
        return header;
    }
}
