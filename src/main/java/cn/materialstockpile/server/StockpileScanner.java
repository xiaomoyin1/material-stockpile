package cn.materialstockpile.server;

import cn.materialstockpile.MaterialStockpile;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 增量扫描：每个任务扫自己的仓库区域，所有任务共享每 tick 的查询预算。
 *
 * <p>为什么必须服务端扫：客户端没打开的箱子根本读不到内容，只有服务端有权威数据。
 *
 * <p>为什么要增量：区域可能有几十万个方块，一次 tick 全扫必然卡服。
 * 每 tick 总量 {@link #BUDGET_PER_TICK} 个坐标，平均分给正在扫的任务；
 * 每个任务扫完一轮发布结果，歇 {@link #RESCAN_DELAY_TICKS} tick 再开始下一轮。
 *
 * <p>真正的循环在 {@link #scan(BlockProbe, TaskData, int)} 里，只依赖「坐标 -> 容器」
 * 这个抽象，所以离线校验可以喂假数据把整条状态机跑一遍。
 */
public final class StockpileScanner {
    /** 每 tick 总共最多查询多少个坐标（所有任务加起来）。 */
    public static final int BUDGET_PER_TICK = 2048;
    /** 单个任务的区域体积上限。 */
    public static final long MAX_VOLUME = 4_000_000L;
    /** 扫完一轮后休息多少 tick 再扫下一轮。 */
    public static final int RESCAN_DELAY_TICKS = 20;

    /** 坐标 -> 容器；null 表示该位置没有已加载的容器。 */
    public interface BlockProbe {
        Container containerAt(int x, int y, int z);

        /** 这个坐标所在区块加载了没有；没加载就别读，也别当成空的。 */
        default boolean isLoaded(int x, int z) {
            return true;
        }
    }

    private static final int[] OFFSET = new int[3];
    private static String lastWarnedSignature = "";

    private StockpileScanner() {
    }

    /** 每 tick 调一次（真实服务器入口）。 */
    public static void tick(MinecraftServer server, StockpileState state) {
        if (server == null || state == null) {
            return;
        }

        List<ActiveTask> ready = new ArrayList<>();
        for (TaskData task : state.tasks.values()) {
            if (task.required.isEmpty() || !task.hasBox) {
                task.scan.reset();
                continue;
            }
            ServerLevel level = resolveLevel(server, task.dim);
            if (level == null) {
                task.scan.reset();
                continue;
            }
            ready.add(new ActiveTask(task, level));
        }
        if (ready.isEmpty()) {
            return;
        }

        int share = Math.max(64, BUDGET_PER_TICK / ready.size());
        for (ActiveTask active : ready) {
            scan(probeFor(active.level), active.task, share);
        }
    }

    private static BlockProbe probeFor(ServerLevel level) {
        return new BlockProbe() {
            // 探针只在同一个服务端 tick 内使用，跨 tick 会重新核对区块加载状态。
            private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            private int lastX = Integer.MIN_VALUE;
            private int lastZ = Integer.MIN_VALUE;

            @Override
            public boolean isLoaded(int x, int z) {
                int cx = x >> 4, cz = z >> 4;
                if (cx == lastX && cz == lastZ) return true;
                if (!level.hasChunk(cx, cz)) return false;
                lastX = cx;
                lastZ = cz;
                return true;
            }

            @Override
            public Container containerAt(int x, int y, int z) {
                BlockState state = level.getBlockState(cursor.set(x, y, z));
                if (!state.hasBlockEntity()) return null;
                BlockPos pos = cursor.immutable();
                // 双箱子：两个方块返回同一个合并容器，只让主半边统计，否则整箱算两遍
                if (ContainerCounter.isSecondaryHalf(state, pos)) {
                    return null;
                }
                if (state.getBlock() instanceof ChestBlock chest) {
                    Container merged = ChestBlock.getContainer(chest, state, level, pos, true);
                    if (merged != null) {
                        return merged;
                    }
                }
                BlockEntity blockEntity = level.getBlockEntity(pos);
                return blockEntity instanceof Container container ? container : null;
            }
        };
    }

    /**
     * 单个任务的扫描状态机：几何变化就重来、冷却中不动、每次最多处理 budget 个坐标，
     * 一轮结束时把结果写回任务（有变化才抬版本号）。
     *
     * @return 这一次实际消耗的预算
     */
    public static int scan(BlockProbe probe, TaskData task, int budget) {
        if (probe == null || task == null || budget <= 0) {
            return 0;
        }
        TaskData.TaskScan scan = task.scan;
        if (task.required.isEmpty() || !task.hasBox) {
            scan.reset();
            return 0;
        }

        String signature = signatureOf(task);
        if (!signature.equals(scan.signature)) {
            scan.signature = signature;
            scan.cursor = 0;
            scan.cooldown = 0;
            scan.accumulator.clear();
            scan.filter.clear();
            scan.filter.addAll(task.required.keySet());
            scan.filter.addAll(task.fillRequired.keySet());
            computeGeometry(task, scan);
            if (scan.volume > MAX_VOLUME) {
                warnOnce(signature, task, scan.volume);
                scan.volume = 0;
            }
            return 0;
        }

        if (scan.volume <= 0) {
            return 0;
        }
        if (scan.cooldown > 0) {
            scan.cooldown--;
            return 0;
        }

        Set<String> filter = scan.filter;
        int processed = 0;
        scan.waitingForChunk = false;
        while (scan.cursor < scan.volume && processed < budget) {
            offsetFor(scan.cursor, scan.sizeX, scan.sizeZ, OFFSET);
            int x = scan.minX + OFFSET[0];
            int y = scan.minY + OFFSET[1];
            int z = scan.minZ + OFFSET[2];

            // 人跑远了区块会卸载：停在这里等它加载，保留上一轮的统计结果
            if (!probe.isLoaded(x, z)) {
                scan.waitingForChunk = true;
                break;
            }

            scan.cursor++;
            processed++;
            Container container = probe.containerAt(x, y, z);
            if (container != null) {
                ContainerCounter.countContainer(container, scan.accumulator, filter);
            }
        }

        if (scan.cursor >= scan.volume) {
            finishRound(task, scan);
            scan.waitingForChunk = false;
        }
        return processed;
    }

    /** 当前这一轮的完成度，0~100。两轮之间（cursor 归零）视为上一轮已完成。 */
    public static int percent(TaskData task) {
        if (task == null) {
            return 100;
        }
        TaskData.TaskScan scan = task.scan;
        if (scan.volume <= 0 || scan.cursor == 0) {
            return 100;
        }
        return (int) Math.min(100L, scan.cursor * 100L / scan.volume);
    }

    private static void finishRound(TaskData task, TaskData.TaskScan scan) {
        task.replaceStored(scan.accumulator);
        scan.accumulator.clear();
        scan.cursor = 0;
        task.lastScanMillis = System.currentTimeMillis();
        // 注意：这里不能把 volume 清零，否则下一轮永远进不来。
        scan.cooldown = RESCAN_DELAY_TICKS;
    }

    private static void computeGeometry(TaskData task, TaskData.TaskScan scan) {
        int[] box = task.box;
        scan.minX = box[0];
        scan.minY = box[1];
        scan.minZ = box[2];
        scan.sizeX = box[3] - box[0] + 1;
        scan.sizeZ = box[5] - box[2] + 1;
        int sizeY = box[4] - box[1] + 1;
        if (scan.sizeX <= 0 || sizeY <= 0 || scan.sizeZ <= 0) {
            scan.volume = 0;
            return;
        }
        scan.volume = (long) scan.sizeX * sizeY * scan.sizeZ;
    }

    /**
     * 线性下标 -> 区域内的相对坐标（x, y, z 写进 out）。
     * 单独放出来是为了能被离线校验穷举验证，别再手写第二份。
     */
    public static void offsetFor(long index, int sizeX, int sizeZ, int[] out) {
        out[0] = (int) (index % sizeX);
        long rest = index / sizeX;
        out[1] = (int) (rest / sizeZ);
        out[2] = (int) (rest % sizeZ);
    }

    private static void warnOnce(String signature, TaskData task, long volume) {
        if (signature.equals(lastWarnedSignature)) {
            return;
        }
        lastWarnedSignature = signature;
        MaterialStockpile.LOGGER.warn("[备货板] 任务「{}」的仓库区域太大（{} 格 > 上限 {}），已跳过扫描。"
                + "请用 Litematica 选区只框住放材料的箱子。", task.name, volume, MAX_VOLUME);
    }

    private static String signatureOf(TaskData task) {
        StringBuilder builder = new StringBuilder(task.dim == null ? "" : task.dim);
        for (int value : task.box) {
            builder.append(':').append(value);
        }
        return builder.toString();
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

    private record ActiveTask(TaskData task, ServerLevel level) {
    }
}
