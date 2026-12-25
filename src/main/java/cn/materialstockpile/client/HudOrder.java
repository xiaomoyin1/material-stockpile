package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import java.util.ArrayList;
import java.util.List;

/**
 * HUD 的排序：**自己认领的材料排到最前面**，组内保留原来的总需求顺序。
 *
 * <p>纯函数、不碰 Minecraft 类型，方便离线把各种组合都验一遍。
 */
public final class HudOrder {
    /** 两类都有缺口时跟随选中的页。只剩一类待收集时，HUD 自动跟随该类。 */
    public static boolean useFillProgress(boolean fillPage, boolean buildingPending,
                                          boolean fillPending, Board.KindCounts counts) {
        if (counts.fill() == 0) return false;
        if (counts.building() == 0) return true;
        if (buildingPending != fillPending) return fillPending;
        return fillPage;
    }

    private HudOrder() {
    }

    /**
     * 把「我认领过的行」提到前面，两组内部各自保持传入顺序（稳定分组）。
     *
     * @param rows       已经排好序的行（一般是需求最多的在前）
     * @param playerName 本地玩家名；空名字视为没有认领信息，原样返回
     */
    public static List<Board.Row> claimsFirst(List<Board.Row> rows, String playerName) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        if (playerName == null || playerName.isBlank()) {
            return rows;
        }

        List<Board.Row> mine = new ArrayList<>();
        List<Board.Row> rest = new ArrayList<>();
        for (Board.Row row : rows) {
            if (row != null && row.claimBy(playerName) > 0) {
                mine.add(row);
            } else {
                rest.add(row);
            }
        }
        if (mine.isEmpty()) {
            return rows;
        }
        mine.addAll(rest);
        return mine;
    }

    /** 我在这份板子上认领了多少种材料。 */
    public static int claimedKinds(List<Board.Row> rows, String playerName) {
        if (rows == null || playerName == null || playerName.isBlank()) {
            return 0;
        }
        int count = 0;
        for (Board.Row row : rows) {
            if (row != null && row.claimBy(playerName) > 0) {
                count++;
            }
        }
        return count;
    }

    /** 只留我认领过的行（HUD 的「只看认领」模式），保持传入顺序。 */
    public static List<Board.Row> claimsOnly(List<Board.Row> rows, String playerName) {
        List<Board.Row> mine = new ArrayList<>();
        if (rows == null || playerName == null || playerName.isBlank()) {
            return mine;
        }
        for (Board.Row row : rows) {
            if (row != null && row.claimBy(playerName) > 0) {
                mine.add(row);
            }
        }
        return mine;
    }
}
