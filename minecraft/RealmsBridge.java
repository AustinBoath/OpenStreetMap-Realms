package realms.bridge;

import java.nio.file.*;
import java.util.concurrent.*;
import journeymap.client.io.FileHandler;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

/** Surface samples only. Never load chunks or retain world references on the I/O thread. */
public final class RealmsBridge implements ClientModInitializer {
    private final ExecutorService writer = new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(2048), Thread.ofPlatform().daemon().factory(), new ThreadPoolExecutor.DiscardPolicy());
    private final ArrayBlockingQueue<Long> queue = new ArrayBlockingQueue<>(8192);
    private Path folder;
    private int ticks;

    public void onInitializeClient() {
        ClientChunkEvents.CHUNK_LOAD.register((level,chunk) -> {
            if (level.dimension().equals(Level.OVERWORLD))
                queue.offer(((long)chunk.getPos().x()<<32) | (chunk.getPos().z()&0xffffffffL));
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            try { tick(client); }
            catch (RuntimeException | LinkageError e) {
                System.err.println("Realms bridge paused: "+e);
                folder=null;
                ticks=1;
            }
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler,client) -> {
            queue.clear(); folder=null; ticks=0;
        });
    }

    private void tick(Minecraft client) {
        var level=client.level;
        if(level==null || !level.dimension().equals(Level.OVERWORLD)) {
            folder=null; queue.clear(); ticks=0; return;
        }
        if(ticks++%60==0) {
            var world=FileHandler.getJMWorldDir(client);
            if(world==null) { folder=null; return; }
            folder=FileHandler.getDimPath(world,level.dimension()).resolve("realms-water");
            Path current=folder;
            writer.execute(()->heartbeat(current));
        }
        if(folder==null) return;
        for(int n=0;n<4 && !queue.isEmpty();n++) {
            long key=queue.remove();
            int cx=(int)(key>>32), cz=(int)key;
            if(!level.hasChunk(cx,cz)) continue;
            byte[] cells=new byte[256];
            for(int i=0;i<256;i++){
                int x=cx*16+i%16,z=cz*16+i/16;
                int y=level.getHeight(Heightmap.Types.WORLD_SURFACE,x,z)-1;
                var pos=new BlockPos(x,y,z);
                var block=level.getBlockState(pos);
                if(block.is(Blocks.DIRT_PATH)) { cells[i]=4; continue; }
                if(block.is(Blocks.DEEPSLATE)||block.is(Blocks.COBBLED_DEEPSLATE)
                    ||block.is(Blocks.COBBLED_DEEPSLATE_SLAB)||block.is(Blocks.POLISHED_DEEPSLATE_SLAB)
                    ||block.is(Blocks.DEEPSLATE_TILE_SLAB)||block.is(Blocks.DEEPSLATE_BRICK_SLAB)) { cells[i]=5; continue; }
                if(block.is(Blocks.CONCRETE.white())||block.is(Blocks.WOOL.white())||block.is(Blocks.DIORITE)
                    ||block.is(Blocks.POLISHED_DIORITE)||block.is(Blocks.QUARTZ_BLOCK)) { cells[i]=6; continue; }
                if(!block.getFluidState().is(FluidTags.WATER)) continue;
                var biome=level.getBiome(pos);
                cells[i]=(byte)(biome.is(BiomeTags.IS_OCEAN)?3:biome.is(BiomeTags.IS_RIVER)?2:1);
            }
            Path target=folder.resolve(cx+","+cz+".bin");
            writer.execute(()->save(target,cells));
        }
    }

    private static void heartbeat(Path dir) {
        try {
            Files.createDirectories(dir);
            Path tmp=Files.createTempFile(dir,"signal",".part");
            try {
                Files.writeString(tmp,"realms-26.2-v1/"+net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getModContainer("realms_bridge").orElseThrow().getMetadata().getVersion().getFriendlyString());
                Files.move(tmp,dir.resolve("bridge.live"),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
            } finally { Files.deleteIfExists(tmp); }
        } catch(Exception e){ System.err.println("Realms connection: "+e); }
    }

    private static void save(Path file, byte[] cells) {
        try {
            if(Files.exists(file)) {
                // Keep the original survey. Supply missing road cells separately to older planets.
                Path patch=file.resolveSibling("ramps").resolve(file.getFileName());
                if(Files.exists(patch)||Files.size(file)!=256)return;
                boolean road=false;
                for(byte c:cells)if(c==5){road=true;break;}
                if(!road)return;
                byte[] old=Files.readAllBytes(file);
                boolean changed=false;
                for(int i=0;i<256;i++)if(old[i]==0 && cells[i]==5){old[i]=5;changed=true;}
                if(!changed)return;
                file=patch;cells=old;
            }
            Files.createDirectories(file.getParent());
            Path tmp=Files.createTempFile(file.getParent(),"chunk",".part");
            try { Files.write(tmp,cells); Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE); }
            finally { Files.deleteIfExists(tmp); }
        } catch(Exception e) { System.err.println("Realms water export: "+e); }
    }
}
