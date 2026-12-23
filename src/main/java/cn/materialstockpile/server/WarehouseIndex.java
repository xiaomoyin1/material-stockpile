package cn.materialstockpile.server;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;

/** 每个任务一份临时索引。只持有坐标和计数，不持有区块、容器或物品堆对象。 */
public final class WarehouseIndex {
    public static final int AUDIT_TICKS = 200;

    /** positions 返回区块内的方块实体位置，未加载时返回 null。 */
    public interface Probe {
        Iterable<BlockPos> positions(int chunkX, int chunkZ);
        boolean loaded(int chunkX, int chunkZ);
        Container at(BlockPos pos);
    }

    private static final class Inventory {
        private final Map<BlockPos, Map<String, Integer>> byPosition = new HashMap<>();
        private final Map<String, Long> totals = new HashMap<>();

        boolean replace(BlockPos pos, Map<String, Integer> contents) {
            Map<String, Integer> old = contents == null ? byPosition.remove(pos) : byPosition.put(pos, contents);
            if (java.util.Objects.equals(old, contents)) return false;
            if (old != null) old.forEach((key, n) -> totals.compute(key, (k, v) -> v == n.longValue() ? null : v - n));
            if (contents != null) contents.forEach((key, n) -> totals.merge(key, (long) n, Long::sum));
            return true;
        }

        void publish(TaskData task) {
            Map<String, Integer> counts = new HashMap<>();
            totals.forEach((key, n) -> counts.put(key, (int) Math.min(n, Integer.MAX_VALUE)));
            task.replaceStored(counts);
            task.lastScanMillis = System.currentTimeMillis();
        }
    }

    private int[] box;
    private int firstX, firstZ, width, chunks, cursor, cooldown;
    private final Set<String> exact = new HashSet<>();
    private final Set<String> filter = new HashSet<>();
    private final LinkedHashSet<BlockPos> changed = new LinkedHashSet<>();
    private final ArrayDeque<BlockPos> pending = new ArrayDeque<>();
    private Inventory current;
    private Inventory audit;
    public boolean waitingForChunk;

    public void reset() {
        box = null;
        filter.clear();
        exact.clear();
        restart();
        waitingForChunk = false;
    }

    private void restart() {
        changed.clear();
        pending.clear();
        current = null;
        audit = null;
        cursor = cooldown = 0;
    }

    private void initialize(TaskData task) {
        reset();
        box = task.box.clone();
        firstX = box[0] >> 4;
        firstZ = box[2] >> 4;
        width = (box[3] >> 4) - firstX + 1;
        chunks = width * ((box[5] >> 4) - firstZ + 1);
        filter.addAll(task.required.keySet());
        filter.addAll(task.fillRequired.keySet());
        exact.addAll(task.fillRequired.keySet());
    }

    private boolean contains(BlockPos pos) {
        return box != null && pos.getX() >= box[0] && pos.getX() <= box[3]
                && pos.getY() >= box[1] && pos.getY() <= box[4]
                && pos.getZ() >= box[2] && pos.getZ() <= box[5];
    }

    public void markChanged(BlockPos pos) {
        if (contains(pos)) changed.add(pos.immutable());
    }

    public boolean unload(int cx, int cz) {
        if (box == null || cx < firstX || cx > (box[3] >> 4) || cz < firstZ || cz > (box[5] >> 4)) {
            return false;
        }
        // task.stored 保留上一个完整结果。重新加载后，完整清点成功才能替换它。
        restart();
        waitingForChunk = true;
        return true;
    }

    public int percent() {
        if (audit == null || chunks == 0) return waitingForChunk ? 0 : 100;
        return Math.max(0, cursor - (pending.isEmpty() ? 0 : 1)) * 100 / chunks;
    }

    public int containerCount() { return current == null ? 0 : current.byPosition.size(); }

    private Map<String, Integer> count(Container container) {
        if (container == null) return null;
        Map<String, Integer> result = new HashMap<>();
        ContainerCounter.countContainer(container, result, filter, exact);
        return result.isEmpty() ? Map.of() : result;
    }

    /** 优先处理标脏的位置，给滚动复核留出预算。任何时候都不发布半轮清点。 */
    public void tick(Probe probe, TaskData task, int budget, int chunkBudget) {
        if (!task.hasBox || task.required.isEmpty() || task.boxVolume() > StockpileScanner.MAX_VOLUME) {
            if (box != null) reset();
            return;
        }
        if (budget <= 0 || chunkBudget <= 0) return;
        if (!Arrays.equals(box, task.box)) initialize(task);
        boolean wasWaiting = waitingForChunk;
        if (cooldown > 0) --cooldown;
        if (cooldown == 0 && audit == null) {
            audit = new Inventory();
            cursor = 0;
        }
        boolean update = false;
        int priority = audit == null ? budget : budget / 2;
        while (priority-- > 0 && !changed.isEmpty()) {
            BlockPos pos = changed.removeFirst();
            if (!probe.loaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                unload(pos.getX() >> 4, pos.getZ() >> 4);
                if (!wasWaiting) task.dirty = true;
                return;
            }
            Map<String, Integer> counts = count(probe.at(pos));
            if (current != null) update |= current.replace(pos, counts);
            if (audit != null) audit.replace(pos, counts);
            --budget;
        }

        while (audit != null && budget > 0) {
            if (pending.isEmpty()) {
                if (cursor == chunks) break;
                if (chunkBudget-- <= 0) break;
                int cx = firstX + cursor % width, cz = firstZ + cursor / width;
                Iterable<BlockPos> positions = probe.positions(cx, cz);
                if (positions == null) {
                    waitingForChunk = true;
                    if (!wasWaiting) task.dirty = true;
                    return;
                }
                for (BlockPos pos : positions) {
                    if (contains(pos)) pending.addLast(pos.immutable());
                }
                cursor++;
                if (pending.isEmpty()) continue;
            }
            BlockPos pos = pending.removeFirst();
            if (!probe.loaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                unload(pos.getX() >> 4, pos.getZ() >> 4);
                if (!wasWaiting) task.dirty = true;
                return;
            }
            audit.replace(pos, count(probe.at(pos)));
            --budget;
        }

        if (audit != null && cursor == chunks && pending.isEmpty()) {
            current = audit;
            audit = null;
            cooldown = AUDIT_TICKS;
            waitingForChunk = false;
            if (wasWaiting) task.dirty = true;
            update = true;
        }
        if (update && !waitingForChunk) current.publish(task);
    }
}
