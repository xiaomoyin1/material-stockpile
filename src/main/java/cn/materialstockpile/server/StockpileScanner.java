package cn.materialstockpile.server;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;

/** 只查询已加载区块的方块实体。每次 tick 内共用一次区块查询结果。 */
public final class StockpileScanner {
    public static final long MAX_VOLUME = 4_000_000L;
    public static final int BUDGET_PER_TICK = 256;
    public static final int CHUNKS_PER_TICK = 64;
    private record Watch(TaskData task, WarehouseIndex scan) {}
    private static final Map<ServerLevel, List<Watch>> watched = new IdentityHashMap<>();

    private StockpileScanner() {}

    public static void registerEvents() {
        ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof Container) changed(level, entity.getBlockPos());
        });
        ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((entity, level) -> {
            if (entity instanceof Container) changed(level, entity.getBlockPos());
        });
        ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            List<Watch> tasks = watched.get(level);
            if (tasks == null) return;
            for (Watch watch : tasks) {
                if (watch.scan().unload(chunk.getPos().x(), chunk.getPos().z())) watch.task().dirty = true;
            }
        });
    }

    public static void clear() { watched.clear(); }

    public static void changed(ServerLevel level, BlockPos pos) {
        if (!level.getServer().isSameThread()) return;
        List<Watch> tasks = watched.get(level);
        if (tasks == null) return;
        for (Watch watch : tasks) watch.scan().markChanged(pos);
    }

    private static int watch(MinecraftServer server, TaskData task, boolean fill) {
        if (!task.hasRegion(fill) || (fill ? task.fillRequired : task.required).isEmpty()) return 0;
        WarehouseIndex index = fill ? task.fillScan : task.scan;
        ServerLevel level = resolveLevel(server, task.regionDim(fill));
        if (level == null) {
            if (!index.waitingForChunk) task.dirty = true;
            index.dimensionUnavailable();
            return 0;
        }
        watched.computeIfAbsent(level, unused -> new ArrayList<>()).add(new Watch(task, index));
        return 1;
    }

    public static void tick(MinecraftServer server, StockpileState state) {
        clear();
        int active = 0;
        for (TaskData task : state.tasks.values()) {
            active += watch(server, task, false);
            active += watch(server, task, true);
        }
        if (active == 0) return;
        int budget = Math.max(2, BUDGET_PER_TICK / active);
        int chunks = Math.max(1, CHUNKS_PER_TICK / active);
        for (var entry : watched.entrySet()) {
            WarehouseIndex.Probe probe = new ChunkProbe(entry.getKey());
            for (Watch watch : entry.getValue()) watch.scan().tick(probe, watch.task(), budget, chunks);
        }
    }

    private static final class ChunkProbe implements WarehouseIndex.Probe {
        private final ServerLevel level;
        private LevelChunk cached;
        ChunkProbe(ServerLevel level) { this.level = level; }

        private LevelChunk chunk(int cx, int cz) {
            if (cached == null || cached.getPos().x() != cx || cached.getPos().z() != cz) {
                cached = level.getChunkSource().getChunkNow(cx, cz);
            }
            return cached;
        }

        @Override public boolean loaded(int cx, int cz) { return chunk(cx, cz) != null; }

        @Override public Iterable<BlockPos> positions(int cx, int cz) {
            LevelChunk chunk = chunk(cx, cz);
            return chunk == null ? null : chunk.getBlockEntitiesPos();
        }

        @Override public Container at(BlockPos pos) {
            LevelChunk chunk = chunk(pos.getX() >> 4, pos.getZ() >> 4);
            // 直接读取物理方块实体。双箱子的两半各有 27 格，每格只计一次，绝不加载邻区块。
            return chunk != null && chunk.getBlockEntity(pos) instanceof Container container ? container : null;
        }
    }

    public static int percent(TaskData task) { return percent(task, false); }

    public static int percent(TaskData task, boolean fill) {
        if (task == null) return 100;
        if (fill && task.separateRegions()) {
            return task.hasRegion(true) && !task.fillRequired.isEmpty() ? task.fillScan.percent() : 100;
        }
        return task.hasBox ? task.scan.percent() : 100;
    }

    public static ServerLevel resolveLevel(MinecraftServer server, String dim) {
        if (server == null || dim == null || dim.isBlank()) {
            return null;
        }
        try {
            ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, Identifier.parse(dim));
            return server.getLevel(key);
        } catch (Throwable t) {
            return null;
        }
    }
}
