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

/** 每个仓库区域一份临时索引。只持有坐标和计数，不持有区块、容器或物品堆对象。 */
public final class WarehouseIndex {
    public static final int AUDIT_TICKS = 200;
    private final boolean fill;

    public WarehouseIndex() { this(false); }
    public WarehouseIndex(boolean fill) { this.fill = fill; }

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

        void publish(TaskData task, boolean fill, Map<String,java.util.LinkedHashMap<String,Integer>> deposits) {
            Map<String, Integer> counts = new HashMap<>();
            totals.forEach((key, n) -> counts.put(key, (int) Math.min(n, Integer.MAX_VALUE)));
            task.publishInventory(fill, counts, deposits);
            task.lastScanMillis = System.currentTimeMillis();
        }
    }

    private int[] box;
    private int firstX, firstZ, width, chunks, cursor, cooldown;
    private ContainerCounter.Filter match;
    private final LinkedHashSet<BlockPos> changed = new LinkedHashSet<>();
    // 每批只处理开始时已入队的位置。后续标脏排到下一批，持续写入也能按批结算。
    private int batchRemaining;
    private boolean publishPending;
    private final ArrayDeque<BlockPos> pending = new ArrayDeque<>();
    private final Map<String, java.util.LinkedHashMap<String,Integer>> deposits = new HashMap<>();
    private Inventory current;
    private Inventory audit;
    public boolean waitingForChunk;

    public void reset() {
        box = null;
        match = null;
        restart();
        waitingForChunk = false;
    }

    private void restart() {
        changed.clear();
        deposits.clear();
        batchRemaining = 0;
        publishPending = false;
        pending.clear();
        current = null;
        audit = null;
        cursor = cooldown = 0;
    }

    private void initialize(TaskData task) {
        boolean waiting = waitingForChunk;
        reset();
        waitingForChunk = waiting;
        box = task.regionBox(fill).clone();
        firstX = box[0] >> 4;
        firstZ = box[2] >> 4;
        width = (box[3] >> 4) - firstX + 1;
        chunks = width * ((box[5] >> 4) - firstZ + 1);
        Set<String> exact = new HashSet<>(task.fillRequired.keySet());
        Set<String> tracked = fill ? exact : new HashSet<>(task.required.keySet());
        if (!task.separateRegions()) tracked.addAll(exact);
        match = new ContainerCounter.Filter(tracked, exact);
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
        // 已有完整结果时，后台滚动复核不产生伪进度。手动重扫会清空 current。
        if (current != null && !waitingForChunk) return 100;
        if (audit == null || chunks == 0) return current == null || waitingForChunk ? 0 : 100;
        return Math.min(99, Math.max(0, cursor - (pending.isEmpty() ? 0 : 1)) * 100 / chunks);
    }

    /** 手动重扫保留仓库所在区块的已知状态和任务库存，等待首次完整结果。 */
    public void refresh() {
        restart();
    }

    void dimensionUnavailable() {
        if (box != null) reset();
        waitingForChunk = true;
    }

    public int containerCount() { return current == null ? 0 : current.byPosition.size(); }

    public boolean settled() {
        return current != null && !waitingForChunk && changed.isEmpty() && !publishPending && batchRemaining == 0;
    }

    public java.util.List<BlockPos> matching(Set<String> items) {
        var result = new java.util.ArrayList<BlockPos>();
        if (items.isEmpty() || !settled()) return result;
        current.byPosition.forEach((pos, contents) -> {
            if (!java.util.Collections.disjoint(items, contents.keySet())) result.add(pos);
        });
        return result;
    }

    boolean tracks(BlockPos pos) {
        return !waitingForChunk && current != null && contains(pos) && current.byPosition.containsKey(pos);
    }

    // 每笔来自一次同步的服务端菜单操作。只挂到下一次完整发布，不用背包减少量推断入库。
    public void recordClick(String name, Map<String,Integer> before, Map<String,Integer> after) {
        if (current == null || waitingForChunk) return;
        // 同一批次中先放后取、箱间搬运都只记净变化，包括最后一件被取走的情况。
        after.forEach((item, n) -> recordChange(name, item, n - before.getOrDefault(item, 0)));
        before.forEach((item, n) -> {
            if (!after.containsKey(item)) recordChange(name, item, -n);
        });
    }

    private void recordChange(String name, String item, int amount) {
        if (amount == 0) return;
        deposits.computeIfAbsent(item, unused -> new java.util.LinkedHashMap<>())
                .merge(name, amount, (a,b) -> Math.clamp((long)a + b, Integer.MIN_VALUE, Integer.MAX_VALUE));
    }

    Map<String, Integer> count(Container container) {
        if (container == null) return null;
        Map<String, Integer> result = new HashMap<>();
        ContainerCounter.countMatching(container, result, match);
        return result.isEmpty() ? Map.of() : result;
    }

    /** 优先处理标脏的位置，给滚动复核留出预算。任何时候都不发布半轮清点。 */
    public void tick(Probe probe, TaskData task, int budget, int chunkBudget) {
        if (!task.hasRegion(fill) || (fill ? task.fillRequired : task.required).isEmpty()
                || TaskData.volumeOf(task.regionBox(fill)) > StockpileScanner.MAX_VOLUME) {
            if (box != null) reset();
            return;
        }
        if (budget <= 0 || chunkBudget <= 0) return;
        if (!Arrays.equals(box, task.regionBox(fill))) initialize(task);
        boolean wasWaiting = waitingForChunk;
        if (cooldown > 0) --cooldown;
        if (cooldown == 0 && audit == null) {
            audit = new Inventory();
            cursor = 0;
        }
        if (batchRemaining == 0) batchRemaining = changed.size();
        boolean auditing = audit != null && (cursor < chunks || !pending.isEmpty());
        int priority = auditing ? budget / 2 : budget;
        while (priority-- > 0 && batchRemaining > 0) {
            BlockPos pos = changed.removeFirst();
            --batchRemaining;
            if (!probe.loaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                unload(pos.getX() >> 4, pos.getZ() >> 4);
                if (!wasWaiting) task.dirty = true;
                return;
            }
            Map<String, Integer> counts = count(probe.at(pos));
            if (current != null) publishPending |= current.replace(pos, counts);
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

        // 即使已遍历完所有区块，也要等同批变化处理完，避免把箱间转移暂时计入两次。
        if (batchRemaining != 0) return;
        if (audit != null && cursor == chunks && pending.isEmpty()) {
            if (current == null || wasWaiting) task.dirty = true;
            current = audit;
            audit = null;
            cooldown = AUDIT_TICKS;
            waitingForChunk = false;
            publishPending = true;
        }
        if ((publishPending || !deposits.isEmpty()) && !waitingForChunk && current != null) {
            current.publish(task, fill, deposits);
            deposits.clear();
            publishPending = false;
        }
    }
}
