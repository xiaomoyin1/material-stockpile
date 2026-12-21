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
    /** 一次最多喂多少种材料（外面收集器的计划表别太夸张）。 */
    public static final int MAX_ITEMS = 64;

    private CollectDemand() {
    }

    public static Map<String, Integer> missingByItem(List<Board.Row> rows) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (rows == null) {
            return out;
        }
        for (Board.Row row : rows) {
            if (out.size() >= MAX_ITEMS) {
                break;
            }
            if (row == null) {
                continue;
            }
            int missing = row.missing();
            if (missing <= 0) {
                continue;
            }
            out.merge(row.id(), missing, Integer::sum);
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
                out.merge(row.id(), row.missing(), Integer::sum);
            }
        }
        return out;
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
