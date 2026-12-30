package cn.materialstockpile.util;

import cn.materialstockpile.net.Board;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把板子上的缺口压成「物品 id -> 还差多少个」，给外部收集器（QuickCraft）用。
 *
 * <p>只要还缺的项；纯数据，不碰 Minecraft 类型，离线可测。
 */
public final class CollectDemand {
    private CollectDemand() {
    }

    public static Map<String, Integer> missingByItem(List<Board.Row> rows) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (rows == null) {
            return out;
        }
        for (Board.Row row : rows) {
            if (row == null) {
                continue;
            }
            int missing = row.missing();
            if (missing <= 0) {
                continue;
            }
            out.merge(row.id(), missing, CollectDemand::sum);
        }
        return out;
    }

    /** 由原始仓库快照生成目标，QuickCraft 会自己扣背包。建筑和填充物中相同的键只发一条请求。 */
    public static Map<String, Integer> warehouseTargets(Board board) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Board.Row row : board.rows) {
            if (!board.isIgnored(row.id()) && row.missing() > 0) out.put(row.id(), row.missing());
        }
        for (Board.Row row : board.fillRows) {
            if (!board.isFillIgnored(row.id()) && row.missing() > 0) {
                out.merge(row.id(), row.missing(), CollectDemand::sum);
            }
        }
        return out;
    }

    /**
     * 快捷收集器稍后会从目标中扣一次背包。先合并选中范围内的原始目标，再整体排除已随身备齐的品种。
     * 同种材料优先分给建筑，因此单独收集填充物时要预留已经分给建筑的数量。
     */
    public static Map<String, Integer> collectTargets(Board board, String player, boolean fillPage,
                                                       boolean currentPage, boolean onlyMine) {
        if (board == null || board.isEmpty() || (onlyMine && (player == null || player.isBlank()))) {
            return Map.of();
        }
        Map<String, Integer> targets = new LinkedHashMap<>();
        java.util.Set<String> pending = new java.util.HashSet<>();
        if (!currentPage || !fillPage) {
            for (Board.Row row : board.rows) {
                if (!board.isIgnored(row.id())) add(targets, pending, row, player, onlyMine);
            }
        }
        if (!currentPage || fillPage) {
            for (Board.Row row : board.fillRows) {
                if (!board.isFillIgnored(row.id())) add(targets, pending, row, player, onlyMine);
            }
        }
        targets.keySet().retainAll(pending);
        if (currentPage && fillPage && !targets.isEmpty()) {
            for (Board.Row row : board.rows) {
                if (row.carried() > 0 && !board.isIgnored(row.id())) {
                    targets.computeIfPresent(row.id(), (key, n) -> sum(n, row.carried()));
                }
            }
        }
        return targets;
    }

    private static void add(Map<String, Integer> targets, java.util.Set<String> pending, Board.Row row,
                            String player, boolean onlyMine) {
        int target = onlyMine ? row.carriedLimit(player) : row.warehouseMissing();
        if (target <= 0) return;
        targets.merge(row.id(), target, CollectDemand::sum);
        if (row.carried() < target) pending.add(row.id());
    }

    private static int sum(int a, int b) {
        return (int) Math.min(Integer.MAX_VALUE, (long) a + b);
    }

    /** 板子现在是不是「有活要干」：有材料且还有缺口。 */
    public static boolean hasDemand(List<Board.Row> rows) {
        if (rows == null) {
            return false;
        }
        for (Board.Row row : rows) {
            if (row != null && row.missing() > 0) {
                return true;
            }
        }
        return false;
    }
}
