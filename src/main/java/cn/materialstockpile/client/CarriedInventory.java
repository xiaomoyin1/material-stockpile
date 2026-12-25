package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.server.ContainerCounter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.Container;

/** 只统计任务涉及的物品。与仓库共用计数器，避免装有物品的盒子又算成空盒。 */
public final class CarriedInventory {
    private final Set<String> tracked = new HashSet<>();
    private final Set<String> exact = new HashSet<>();

    public CarriedInventory(Board board) {
        for (Board.Row row : board.rows) tracked.add(row.id());
        for (Board.Row row : board.fillRows) {
            tracked.add(row.id());
            exact.add(row.id());
        }
    }

    public Map<String, Integer> count(Container inventory) {
        if (inventory == null || tracked.isEmpty()) return Map.of();
        Map<String, Integer> counts = new HashMap<>();
        ContainerCounter.countContainer(inventory, counts, tracked, exact);
        return counts;
    }
}
