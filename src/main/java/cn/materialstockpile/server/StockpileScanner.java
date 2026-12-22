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
    private static final Map<ServerLevel, List<TaskData>> watched = new IdentityHashMap<>();

    private StockpileScanner() {}

    public static void registerEvents() {
        ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof Container) changed(level, entity.getBlockPos());
        });
        ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((entity, level) -> {
            if (entity instanceof Container) changed(level, entity.getBlockPos());
        });
        ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            List<TaskData> tasks = watched.get(level);
            if (tasks == null) return;
            for (TaskData task : tasks) {
                if (task.scan.unload(chunk.getPos().x(), chunk.getPos().z())) task.dirty = true;
            }
        });
    }

    public static void clear() { watched.clear(); }

    public static void changed(ServerLevel level, BlockPos pos) {
        if (!level.getServer().isSameThread()) return;
        List<TaskData> tasks = watched.get(level);
        if (tasks == null) return;
        for (TaskData task : tasks) task.scan.markChanged(pos);
    }

    public static void tick(MinecraftServer server, StockpileState state) {
        clear();
        int active = 0;
        for (TaskData task : state.tasks.values()) {
            if (!task.hasBox || task.required.isEmpty()) continue;
            ServerLevel level = resolveLevel(server, task.dim);
            if (level == null) {
                task.scan.reset();
                continue;
            }
            watched.computeIfAbsent(level, unused -> new ArrayList<>()).add(task);
            ++active;
        }
        if (active == 0) return;
        int budget = Math.max(2, BUDGET_PER_TICK / active);
        int chunks = Math.max(1, CHUNKS_PER_TICK / active);
        for (var entry : watched.entrySet()) {
            WarehouseIndex.Probe probe = new ChunkProbe(entry.getKey());
            for (TaskData task : entry.getValue()) task.scan.tick(probe, task, budget, chunks);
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

    public static int percent(TaskData task) { return task == null ? 100 : task.scan.percent(); }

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
