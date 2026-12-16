package realms;

import java.io.IOException;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Geographic import into a Concept-mode planet.
 * Default path uses the native OpenStreetMap editing API (map?bbox=…) with automatic
 * subdivision (JOSM-style). Overpass remains available as a fallback when
 * -Drealms.concept.overpass=true is set, or when the native path fails entirely.
 * Only the local planet transaction receives writes.
 */
final class ConceptImport {
    static final String CREDIT = "<a href='https://www.openstreetmap.org/copyright' target='_blank' rel='noopener'>© OpenStreetMap contributors · ODbL</a>";
    interface Decoded { Map<Key,Item> fetch(String query) throws Exception; }
    private final Decoded source;
    private final boolean forceOverpass;
    private final AtomicBoolean busy = new AtomicBoolean();
    ConceptImport() {
        source = ConceptOverpass::fetch;
        forceOverpass = Boolean.getBoolean("realms.concept.overpass");
    }
    ConceptImport(TerritoryBackup.Source fixture) {
        source = q -> decode(fixture.fetch(q));
        forceOverpass = true;
    }

    record Result(int status, Map<String,Object> body) {}
    record Key(char kind,long id) {}
    record Item(Elem elem,String snapshot) {}
    static Result error(int status,String code,String message) {
        return new Result(status,Map.of("code",code,"message",message));
    }

    /** Import a local .osm XML export. Coordinates stay at their original lat/lon. */
    Result runFile(GeoDb db, long uid, String xml, String label) {
        if (!busy.compareAndSet(false, true)) return error(409, "busy", "Another import is running. Try again shortly.");
        try {
            if (xml == null || xml.isBlank() || !xml.contains("<osm"))
                return error(400, "file", "Not a valid OSM XML file. Export .osm from OpenStreetMap or JOSM.");
            if (xml.length() > 48 * 1024 * 1024)
                return error(413, "too_large", "File is too large (48 MiB limit). Use a regional extract or smaller export.");
            Map<Key, Item> items = OsmApiDownloader.parseOsmXml(xml);
            if (items.isEmpty()) return error(400, "empty", "No map features found in that file.");
            if (items.size() > Integer.getInteger("realms.concept.maxObjects", 50000))
                throw new TerritoryBackup.TooLarge("objects");
            String bounds = boundsOf(items);
            int count = 0;
            try {
                db.bulkLoad(uid, "OSM file import · © OpenStreetMap contributors (ODbL)"
                        + (label == null || label.isBlank() ? "" : " · " + label),
                    b -> store(b, items, bounds));
                count = items.size();
            } catch (NoNewData ignored) { /* already present */ }
            return new Result(200, Map.of(
                "added", count,
                "received", items.size(),
                "bounds", bounds,
                "method", "osm-file"));
        } catch (TerritoryBackup.TooLarge large) {
            return error(413, "too_large", "File has too many objects. Split the export and try again.");
        } catch (ApiError conflict) {
            return error(conflict.status, "conflict", conflict.getMessage());
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            failure.printStackTrace();
            String detail = failure.getMessage();
            if (detail == null || detail.isBlank()) detail = "Check the file and try again";
            return error(500, "storage", "Import failed. " + detail);
        } finally {
            busy.set(false);
        }
    }

    static String boundsOf(Map<Key, Item> items) {
        double minLat = 90, minLon = 180, maxLat = -90, maxLon = -180;
        boolean any = false;
        for (Item it : items.values()) {
            if (it.elem.type != 'n' || !it.elem.hasLoc) continue;
            any = true;
            double la = it.elem.lat / 1e7, lo = it.elem.lon / 1e7;
            minLat = Math.min(minLat, la); maxLat = Math.max(maxLat, la);
            minLon = Math.min(minLon, lo); maxLon = Math.max(maxLon, lo);
        }
        if (!any) return "0,0,0,0";
        return String.format(Locale.ROOT, "%.7f,%.7f,%.7f,%.7f", minLon, minLat, maxLon, maxLat);
    }

    Result run(GeoDb db,long uid,String bounds) {
        if(!busy.compareAndSet(false,true)) return error(409,"busy","Another import is running. Try again shortly.");
        try {
            double[] box=Arrays.stream(bounds.split(",",-1)).mapToDouble(Double::parseDouble).toArray();
            if(box.length!=4) throw new NumberFormatException();
            double w=box[0],s=box[1],e=box[2],n=box[3];
            if(!(w>=-180 && w<e && e<=180 && s>=-90 && s<n && n<=90)) throw new NumberFormatException();
            double area=6371.0088*6371.0088*Math.toRadians(e-w)*(Math.sin(Math.toRadians(n))-Math.sin(Math.toRadians(s)));
            // Larger areas are fine with the native API + subdivision; keep a hard ceiling so a
            // mistaken whole-continent selection cannot run for hours against the public servers.
            int maxKm2 = Integer.getInteger("realms.concept.maxKm2", forceOverpass ? 4 : 25);
            if(area > maxKm2) throw new TerritoryBackup.TooLarge("area");

            Map<Key,Item> loaded;
            String method;
            if (forceOverpass) {
                String bbox = String.format(Locale.ROOT, "%.8f,%.8f,%.8f,%.8f", s, w, n, e);
                try { loaded = source.fetch("nwr("+bbox+");(._;>>;);out body qt;out count;"); }
                catch (RuntimeException bad) {
                    return error(502, "incomplete", "Incomplete or invalid OSM data. Nothing imported. Try a smaller area.");
                }
                method = "overpass";
            } else {
                OsmApiDownloader downloader = new OsmApiDownloader();
                try {
                    loaded = downloader.download(w, s, e, n);
                    method = "osm-api";
                } catch (Exception nativeFail) {
                    // Optional fallback to Overpass if the native path is completely unavailable.
                    if (Boolean.getBoolean("realms.concept.overpassFallback")) {
                        String bbox = String.format(Locale.ROOT, "%.8f,%.8f,%.8f,%.8f", s, w, n, e);
                        loaded = source.fetch("nwr("+bbox+");(._;>>;);out body qt;out count;");
                        method = "overpass-fallback";
                    } else {
                        throw nativeFail;
                    }
                }
            }
            final Map<Key,Item> items = loaded;

            // Resolve incomplete ways/relations by ensuring referenced nodes/members exist
            // (native map endpoint already returns child nodes for ways in the bbox; relations
            // may still reference objects outside – those memberships are kept as-is).
            int count = 0;
            if (!items.isEmpty()) {
                try {
                    db.bulkLoad(uid, "OpenStreetMap import · © OpenStreetMap contributors (ODbL)",
                        b -> store(b, items, bounds));
                    count = items.size();
                } catch (NoNewData ignored) { /* rollback an empty changeset */ }
            }
            return new Result(200, Map.of(
                "added", count,
                "received", items.size(),
                "areaKm2", area,
                "method", method));
        } catch(NumberFormatException bad) {
            return error(400,"bounds","Invalid viewport. Recentre the map and try again.");
        } catch(TerritoryBackup.TooLarge large) {
            return error(413,"too_large","Area too large to import. Zoom in and try again.");
        } catch(ApiError conflict) {
            return error(conflict.status,"conflict",conflict.getMessage());
        } catch(ConceptOverpass.Unavailable offline) {
            return error(502,"network","Import failed. "+offline.getMessage()+". Check your connection or try a smaller view.");
        } catch(IOException network) {
            String detail=network.getMessage();
            if(detail==null || detail.isBlank()) detail="Connection interrupted";
            return error(502,"network",detail+". No data imported. Retry the import.");
        } catch(Exception failure) {
            if(failure instanceof InterruptedException) Thread.currentThread().interrupt();
            failure.printStackTrace();
            String detail=failure.getMessage();
            if(detail==null || detail.isBlank()) detail="Check storage and try again";
            return error(500,"storage","Import failed. "+detail);
        } finally { busy.set(false); }
    }

    static void check(boolean valid) { if(!valid) throw new IllegalArgumentException(); }

    @SuppressWarnings("unchecked")
    static Map<Key,Item> decode(String raw) throws TerritoryBackup.TooLarge {
        var response=Json.parseObject(raw);
        check(!response.containsKey("remark"));
        var rows=(List<Map<String,Object>>)response.get("elements");
        if(rows.size()-1>Integer.getInteger("realms.concept.maxObjects",50000))
            throw new TerritoryBackup.TooLarge("objects");
        // A final Overpass count distinguishes a complete response from a partial result.
        var tail=rows.remove(rows.size()-1);
        check("count".equals(tail.get("type")) &&
            String.valueOf(rows.size()).equals(((Map<?,?>)tail.get("tags")).get("total")));
        Map<Key,Item> items=new LinkedHashMap<>();
        for(var row:rows) {
            Elem x=TerritoryBackup.element(row);
            check(row.get("id") instanceof Long && x.id>0);
            for(var tag:x.tags.entrySet()) check(!tag.getKey().isEmpty() && tag.getValue()!=null);
            if(x.type=='n') {
                check(Math.abs(TerritoryBackup.num(row,"lat"))<=90 && Math.abs(TerritoryBackup.num(row,"lon"))<=180);
                x.hasLoc=true;
            } else if(x.type=='w') {
                check(x.nodes.length>=2 && Arrays.stream(x.nodes).distinct().limit(2).count()==2);
                for(Object id:(List<?>)row.get("nodes")) check(id instanceof Long);
            } else {
                for(var m:x.members) check(m.role()!=null && m.role().length()<=255);
                for(var m:(List<Map<?,?>>)row.get("members")) check(m.get("ref") instanceof Long);
            }
            check(items.put(new Key(x.type,x.id),new Item(x,Json.compact(row)))==null);
        }
        for(var item:items.values()) {
            for(long id:item.elem.nodes) check(items.containsKey(new Key('n',id)));
            for(var m:item.elem.members) check(items.containsKey(new Key(m.type(),m.ref())));
        }
        return items;
    }

    static class NoNewData extends Exception {}
    static long resolve(Map<Key,Long> ids,Key key) {
        Long id=ids.get(key);
        if(id==null) throw new ApiError(409,"Import data is incomplete (missing "+Elem.typeName(key.kind)+" "+key.id+"). Try a slightly larger view.");
        if(id<0) throw new ApiError(409,"A required feature was deleted locally. Import cancelled to preserve your edits.");
        return id;
    }

    /** True when every node/member referenced by e is present in the downloaded set or already mapped. */
    static boolean complete(Elem e, Map<Key,Long> ids) {
        if(e.type=='w') {
            if(e.nodes==null || e.nodes.length<2) return false;
            for(long n:e.nodes) if(!ids.containsKey(new Key('n',n))) return false;
            return true;
        }
        if(e.type=='r') {
            if(e.members==null) return false;
            for(var m:e.members) if(!ids.containsKey(new Key(m.type(),m.ref()))) return false;
            return true;
        }
        return true;
    }

    static void store(GeoDb.Bulk b,Map<Key,Item> items,String bounds) throws Exception {
        Connection c=b.transaction();
        Map<Key,Long> ids=new HashMap<>();
        if(items.isEmpty()) throw new NoNewData();
        try(var find=c.prepareStatement("SELECT local_id FROM concept_sources WHERE kind=? AND osm_id=?");
            var add=c.prepareStatement("INSERT INTO concept_sources(kind,osm_id,local_id,cs,snapshot) VALUES(?,?,?,?,?)");
            var log=c.prepareStatement("INSERT INTO concept_imports VALUES(?,?,?,?)")) {
            for(var it=items.entrySet().iterator();it.hasNext();) {
                var entry=it.next();
                Key key=entry.getKey();
                find.setString(1,String.valueOf(key.kind)); find.setLong(2,key.id);
                try(var rs=find.executeQuery()) {
                    if(rs.next()) {
                        long id=rs.getLong(1);
                        String table=Elem.typeName(key.kind)+"s";
                        try(var q=c.prepareStatement("SELECT visible FROM "+table+" WHERE id=?")) {
                            q.setLong(1,id);
                            try(var row=q.executeQuery()) { ids.put(key,row.next() && row.getBoolean(1)?id:-id); }
                        }
                        it.remove();
                        continue;
                    }
                }
                long id=b.reserve(key.kind);
                ids.put(key,id);
                add.setString(1,String.valueOf(key.kind)); add.setLong(2,key.id);
                add.setLong(3,id); add.setLong(4,b.changeset()); add.setString(5,entry.getValue().snapshot);
                add.executeUpdate();
            }
            // Resolve dependencies from prior imports as well as this transaction.
            for (var entry : items.entrySet()) {
                Elem x = entry.getValue().elem;
                Set<Key> required = new HashSet<>();
                if (x.nodes != null) for (long n : x.nodes) required.add(new Key('n', n));
                if (x.members != null) for (var m : x.members) required.add(new Key(m.type(), m.ref()));
                for (Key key : required) {
                    if (!ids.containsKey(key)) {
                        find.setString(1, String.valueOf(key.kind));
                        find.setLong(2, key.id);
                        try (var rs = find.executeQuery()) {
                            if (rs.next()) {
                                long id = rs.getLong(1);
                                try (var q = c.prepareStatement("SELECT visible FROM " + Elem.typeName(key.kind) + "s WHERE id=?")) {
                                    q.setLong(1, id);
                                    try (var row = q.executeQuery()) {
                                        ids.put(key, row.next() && row.getBoolean(1) ? id : -id);
                                    }
                                }
                            }
                        }
                    }
                    resolve(ids, key);
                }
            }
            if(items.isEmpty()) throw new NoNewData();
            log.setLong(1,b.changeset()); log.setString(2,bounds);
            log.setLong(3,System.currentTimeMillis()/1000);
            log.setString(4,"© OpenStreetMap contributors · ODbL 1.0 · https://www.openstreetmap.org/copyright");
            log.executeUpdate();
            // Nodes must precede way bounding box calculation. Preallocated IDs allow cyclic relations.
            for(char kind:new char[]{'n','w','r'}) for(var entry:items.entrySet()) {
                Elem x=entry.getValue().elem;
                if(x.type!=kind) continue;
                x.id=ids.get(entry.getKey());
                if(x.nodes==null) x.nodes=new long[0];
                if(x.members==null) x.members=new ArrayList<>();
                for(int i=0;i<x.nodes.length;i++) x.nodes[i]=resolve(ids,new Key('n',x.nodes[i]));
                x.members.replaceAll(m->new Elem.Member(m.type(),resolve(ids,new Key(m.type(),m.ref())),m.role()));
                b.original(x);
            }
        }
    }

    static String toolbar() {
        return """
        <style>
        #id-container{height:calc(100% - 48px)}
        #concept{display:flex;align-items:center;gap:14px;padding:0 14px;height:48px;background:#163c36;color:white;font:14px system-ui}
        #concept button{background:#ffda94;color:#17322d;border:0;border-radius:6px;font:bold 13px system-ui;padding:8px 13px;cursor:pointer}
        #concept button:disabled{opacity:.65;cursor:wait}
        #concept a{margin-left:auto;color:#e0ede7;font-size:12px}
        #concept-message{position:fixed;bottom:58px;left:50%;transform:translateX(-50%);z-index:10000;background:#173c36;color:white;border-radius:8px;padding:12px 18px;box-shadow:0 4px 16px #0003}
        #concept-message:empty{display:none}
        @media(max-width:680px){#concept{gap:6px;padding:0 6px;font-size:12px}#concept button,#concept a{font-size:11px}}
        </style>
        <div id="concept"><strong>Concept Mode</strong>
        <button type="button" id="concept-import">Import from OpenStreetMap</button>
        <button type="button" id="concept-load">Load OSM file…</button>
        <input type="file" id="concept-file" accept=".osm,application/xml,text/xml" hidden>
        <span role="status" id="concept-message"></span>
        """ + CREDIT + """
        </div>
        <script>
        (function(){
          const panel=document.querySelector('#concept');
          const button=panel.querySelector('#concept-import');
          const loadBtn=panel.querySelector('#concept-load');
          const fileInput=panel.querySelector('#concept-file');
          const message=document.querySelector('#concept-message'), editor=document.querySelector('#id-container');
          document.body.prepend(panel);
          let timer;
          function notify(text){
            clearTimeout(timer);
            message.textContent=text;
            timer=setTimeout(()=>message.textContent='',text.startsWith('Import failed')?30000:9000);
          }
          function refreshEditor(){
            const ctx=window.context;
            if(ctx && ctx.mode && ctx.mode() && ctx.mode().id==='browse' && !ctx.history().hasChanges()){
              ctx.connection().reset();
              ctx.loadTiles(ctx.projection);
            }
          }
          loadBtn.onclick=()=>fileInput.click();
          fileInput.onchange=async function(){
            const file=fileInput.files && fileInput.files[0];
            fileInput.value='';
            if(!file) return;
            loadBtn.disabled=button.disabled=editor.inert=true;
            loadBtn.textContent='Loading…';
            message.textContent='';
            try{
              const xml=await file.text();
              const res=await fetch('/concept/import-file?name='+encodeURIComponent(file.name),
                {method:'POST',headers:{'X-Realms-Import':'1','Content-Type':'application/xml'},body:xml});
              if(res.status===401||res.status===403) return notify('Log in with editing permission to import.');
              const data=await res.json();
              if(!res.ok) return notify(data.message||'Import failed');
              refreshEditor();
              const placed=data.bounds && data.bounds!=='0,0,0,0'
                ? ' Placed at original coordinates ('+data.bounds+').' : '';
              notify((data.added?data.added+' objects loaded from '+file.name+'.':'Already imported.')+placed+' Save edits to this planet only.');
            }catch(err){ notify('Could not read that file. Use an .osm export from OpenStreetMap.'); }
            finally{ loadBtn.disabled=button.disabled=editor.inert=false; loadBtn.textContent='Load OSM file…'; }
          };
          button.onclick=async function(){
            const ctx=window.context;
            if(!ctx || !ctx.mode()) return notify('Wait for iD to finish loading.');
            if(ctx.history().hasChanges() || ctx.mode().id!=='browse')
              return notify('Save any pending edits and return to browse mode before importing.');
            const extent=ctx.map().extent();
            const bounds=[...extent[0],...extent[1]].join(',');
            button.disabled=loadBtn.disabled=editor.inert=true;
            button.textContent='Importing…';
            const wait=setTimeout(()=>button.textContent='Downloading from OpenStreetMap…',8000);
            message.textContent='';
            try {
              const res=await fetch('/concept/import?bbox='+encodeURIComponent(bounds),
                {method:'POST',headers:{'X-Realms-Import':'1'}});
              if(res.status===401 || res.status===403) return notify('Log in with editing permission to import.');
              const data=await res.json();
              if(!res.ok) return notify(data.message);
              if(!data.received) return notify('No OpenStreetMap features found in this view.');
              if(ctx.history().hasChanges() || ctx.mode().id!=='browse')
                return notify('Import saved locally. Save your edits and refresh to see it.');
              ctx.connection().reset();
              ctx.loadTiles(ctx.projection);
              notify(data.added ? data.added+' objects imported locally. Save edits to this planet only.' :
                'Already imported. Your local changes are preserved.');
            } catch(err) { notify('Could not confirm the import. It is safe to retry.'); }
            finally { clearTimeout(wait); button.disabled=loadBtn.disabled=editor.inert=false; button.textContent='Import from OpenStreetMap'; }
          };
        })();
        </script>
        """;
    }
}
