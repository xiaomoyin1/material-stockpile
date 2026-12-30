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

    /** 只看本人时，先扣已归属本人的交付，再以实际剩余缺口为上限。 */
    public static Board myShare(Board board, String me) {
        Board mine = new Board();
        if (me == null || me.isBlank()) return mine;
        for (Board.Row row : board.rows) {
            if (!board.isIgnored(row.id())) addShare(mine.rows, row, me);
        }
        for (Board.Row row : board.fillRows) {
            if (!board.isFillIgnored(row.id())) addShare(mine.fillRows, row, me);
        }
        return mine;
    }

    private static void addShare(List<Board.Row> rows, Board.Row row, String me) {
        int claimed = Math.min(row.need(), row.claimBy(me));
        if (claimed <= 0) return;
        int limit = Math.min(claimed, row.carriedLimit(me));
        int carried = Math.min(limit, row.carried());
        rows.add(new Board.Row(row.id(), claimed, claimed - limit + carried, row.claims(), carried));
    }

    /** 只有存在有效需求、对应仓库均已清点且实际库存达标，才算全部入库。 */
    public record WarehouseStatus(boolean hasDemand, boolean shortage, String warning) {
        public boolean verified() { return hasDemand && warning.isEmpty(); }
        public boolean allReady() { return verified() && !shortage; }
    }

    public static WarehouseStatus warehouseStatus(Board board) {
        boolean building = false, fill = false, shortage = false;
        for (Board.Row row : board.rows) {
            if (row.need() <= 0 || board.isIgnored(row.id())) continue;
            building = true;
            if (row.warehouseMissing() > 0) {
                shortage = true;
                break;
            }
        }
        for (Board.Row row : board.fillRows) {
            if (row.need() <= 0 || board.isFillIgnored(row.id())) continue;
            fill = true;
            if (shortage || row.warehouseMissing() > 0) {
                shortage = true;
                break;
            }
        }
        String warning;
        if (board.separateRegions()) {
            String a = building ? warning("建筑仓", board.region(false)) : "";
            String b = fill ? warning("容器仓", board.region(true)) : "";
            warning = a.isEmpty() ? b : b.isEmpty() ? a : a + "　" + b;
        } else {
            warning = building || fill ? warning("仓库", board.region(false)) : "";
        }
        return new WarehouseStatus(building || fill, shortage, warning);
    }

    private static String warning(String label, Board.Region region) {
        if (!region.hasBox()) return "未设" + label;
        if (!region.loaded()) return label + "未加载，按上次库存";
        if (region.scanPercent() < 100) return label + "正在核对 " + Math.max(0, region.scanPercent()) + "%";
        return "";
    }

    public static String readyText(Board display, String me, boolean personal, WarehouseStatus status) {
        if (status.allReady()) return "全部入库";
        boolean carried = false, outstanding = false;
        for (Board.Row row : display.rows) {
            if (display.isIgnored(row.id())) continue;
            carried |= row.carried() > 0;
            outstanding |= personal && row.outstandingBy(me) > 0;
        }
        for (Board.Row row : display.fillRows) {
            if (display.isFillIgnored(row.id())) continue;
            carried |= row.carried() > 0;
            outstanding |= personal && row.outstandingBy(me) > 0;
        }
        if (personal && !outstanding) {
            return status.verified() ? "我的份额已交付，团队仍有缺口" : "我的份额已交付，库存待核对";
        }
        if (!status.verified()) return carried ? "随身已备齐，库存待核对" : "库存待核对";
        if (carried) return personal ? "我的份额随身已备齐" : "随身已备齐，等待入库";
        return "我的份额无需再收集";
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
