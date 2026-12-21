package cn.materialstockpile.util;

import cn.materialstockpile.net.Board;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 批量认领的计算：把「选中的若干材料」换算成「每种材料我要认领到多少」。
 *
 * <p>认领报文发的是**绝对值**（服务端覆盖式写入），所以这里算的也是目标值；
 * 只把真正发生变化的材料放进结果，避免发一堆无意义的包。
 *
 * <p>纯数据计算，不碰 Minecraft 类型，离线可测。
 */
public final class ClaimPlanner {
    /** 单次最多提交多少种材料（报文 32 KB 上限内足够用）。 */
    public static final int MAX_BATCH = 64;

    private ClaimPlanner() {
    }

    /** 每种材料我最多还能认领多少（缺口 - 别人已认领的，不缩减已有认领）。 */
    public static int allowedFor(Board.Row row, String me) {
        if (row == null) {
            return 0;
        }
        int mine = row.claimBy(me);
        int others = row.claimTotal() - mine;
        return Math.max(mine, row.missing() - others);
    }

    /** 每项加 {@code delta}（不超过各自上限），返回「需要提交的变化」。 */
    public static Map<String, Integer> planAdd(List<Board.Row> rows, String me, int delta) {
        Map<String, Integer> plan = new LinkedHashMap<>();
        if (rows == null || delta <= 0) {
            return plan;
        }
        for (Board.Row row : rows) {
            if (plan.size() >= MAX_BATCH) {
                break;
            }
            if (row == null) {
                continue;
            }
            int mine = row.claimBy(me);
            int target = Math.min(allowedFor(row, me), mine + delta);
            if (target != mine) {
                plan.put(row.id(), target);
            }
        }
        return plan;
    }

    /** 每项都认领到上限（把无人认领的余额吃满）。 */
    public static Map<String, Integer> planFill(List<Board.Row> rows, String me) {
        Map<String, Integer> plan = new LinkedHashMap<>();
        if (rows == null) {
            return plan;
        }
        for (Board.Row row : rows) {
            if (plan.size() >= MAX_BATCH) {
                break;
            }
            if (row == null) {
                continue;
            }
            int mine = row.claimBy(me);
            int target = allowedFor(row, me);
            if (target != mine) {
                plan.put(row.id(), target);
            }
        }
        return plan;
    }

    /**
     * 一键认领全部：每项认到「我的认领 + 还没人认领的缺口」。
     *
     * <p>和 {@link #planFill} 的区别：这里按**缺口**算，而不是按需求算——
     * 仓库里已经收齐的部分不该再占认领额度。缺口为 0、或缺口已被别人认领完的行都会被跳过。
     */
    public static Map<String, Integer> planFillMissing(List<Board.Row> rows, String me) {
        Map<String, Integer> plan = new LinkedHashMap<>();
        if (rows == null) {
            return plan;
        }
        for (Board.Row row : rows) {
            if (plan.size() >= MAX_BATCH) {
                break;
            }
            if (row == null) {
                continue;
            }
            int mine = row.claimBy(me);
            int unclaimed = Math.max(0, row.unclaimedMissing());
            int target = (int) Math.min((long) row.need(), (long) mine + unclaimed);
            if (target != mine) {
                plan.put(row.id(), target);
            }
        }
        return plan;
    }

    /** 撤销我在这几项上的认领。 */
    public static Map<String, Integer> planRelease(List<Board.Row> rows, String me) {
        Map<String, Integer> plan = new LinkedHashMap<>();
        if (rows == null) {
            return plan;
        }
        for (Board.Row row : rows) {
            if (plan.size() >= MAX_BATCH) {
                break;
            }
            if (row == null) {
                continue;
            }
            if (row.claimBy(me) > 0) {
                plan.put(row.id(), 0);
            }
        }
        return plan;
    }
}
