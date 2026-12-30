package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.server.ContainerCounter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.Container;

/** 只统计当前玩家认领且仓库仍缺的物品。与仓库共用计数器，避免装有物品的盒子又算成空盒。 */
public final class CarriedInventory {
    private final Map<String, Integer> limits = new HashMap<>();
    private final ContainerCounter.Filter match;
    private final String player;

    public CarriedInventory(Board board, String player) {
        this.player = player == null ? "" : player;
        if (!this.player.isBlank()) {
            for (Board.Row row : board.rows) {
                if (!board.isIgnored(row.id())) track(row);
            }
            for (Board.Row row : board.fillRows) {
                if (!board.isFillIgnored(row.id())) track(row);
            }
        }
        if (limits.isEmpty()) {
            match = null;
        } else {
            Set<String> exact = new HashSet<>();
            for (Board.Row row : board.fillRows) exact.add(row.id());
            match = new ContainerCounter.Filter(limits.keySet(), exact);
        }
    }

    private void track(Board.Row row) {
        int limit = row.carriedLimit(player);
        if (limit > 0) limits.merge(row.id(), limit, (a,b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
    }

    public String player() {
        return player;
    }

    public boolean isEmpty() {
        return limits.isEmpty();
    }

    /** 超出本人的两页认领总量时不再影响界面，减少重新排序和图标重建。 */
    public Map<String, Integer> countForDisplay(Container inventory) {
        var counts = count(inventory);
        if (!counts.isEmpty()) counts.replaceAll((id, n) -> Math.min(n, limits.get(id)));
        return counts;
    }

    public Map<String, Integer> count(Container inventory) {
        if (inventory == null || limits.isEmpty()) return Map.of();
        Map<String, Integer> counts = new HashMap<>();
        ContainerCounter.countMatching(inventory, counts, match);
        return counts;
    }
}
