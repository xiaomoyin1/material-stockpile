package cn.materialstockpile.server;

import cn.materialstockpile.net.Payloads;
import cn.materialstockpile.storagehook.DoubleChestAccess;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.block.entity.BlockEntity;

public final class WarehouseActions {
    private WarehouseActions() {}

    private record Part(Container container, BlockEntity entity) {}

    public static final class Click {
        private final String player;
        private final Map<WarehouseIndex, List<Part>> groups = new HashMap<>();
        private final Map<WarehouseIndex, Map<String,Integer>> before = new HashMap<>();

        private Click(String player) { this.player = player; }

        private void add(TaskData task, Container storage) {
            if (!(storage instanceof BlockEntity be) || !(be.getLevel() instanceof ServerLevel level)) return;
            for (int side = 0; side < 2; side++) {
                boolean fill = side == 1;
                if (!task.hasRegion(fill)) continue;
                WarehouseIndex index = task.index(fill);
                if (!index.tracks(be.getBlockPos()) ||
                        level != StockpileScanner.resolveLevel(level.getServer(), task.regionDim(fill))) continue;
                groups.computeIfAbsent(index, unused -> new ArrayList<>()).add(new Part(storage, be));
            }
        }

        private Map<String,Integer> totals(WarehouseIndex index, List<Part> parts) {
            Map<String,Integer> counts = new HashMap<>();
            for (Part p : parts) index.count(p.container()).forEach((id,n) ->
                    counts.merge(id, n, (a,b) -> (int)Math.min(Integer.MAX_VALUE,(long)a+b)));
            return counts;
        }

        public void finish() {
            groups.forEach((index, parts) -> {
                var old = before.get(index);
                var now = totals(index, parts);
                if (now.equals(old)) return;
                for (Part p : parts) index.markChanged(p.entity().getBlockPos());
                index.recordClick(player, old, now);
            });
        }
    }

    public static Click before(AbstractContainerMenu menu, ServerPlayer player) {
        if (menu.slots.isEmpty() || player.inventoryMenu == menu) return null;
        // 常规箱子、木桶、潜影盒、双箱。跳过工作台和其它无法归属的菜单，绝不读取玩家背包。
        var storage = menu.slots.get(0).container;
        if (!(storage instanceof BlockEntity) && !(storage instanceof DoubleChestAccess)) return null;
        String name = StockpileServer.nameOf(player);
        TaskData task = StockpileServer.state().selectedTask(name);
        if (task == null || (task.claims.isEmpty() && task.fillClaims.isEmpty())) return null;
        Click click = new Click(name);
        if (storage instanceof DoubleChestAccess both) {
            click.add(task, both.materialstockpile$first());
            click.add(task, both.materialstockpile$second());
        } else click.add(task, storage);
        if (click.groups.isEmpty()) return null;
        click.groups.forEach((index, parts) -> click.before.put(index, click.totals(index, parts)));
        return click;
    }

    static void handle(String op, String id, JsonObject root, ServerPlayer player) {
        String name = StockpileServer.nameOf(player);
        TaskData task = StockpileServer.state().selectedTask(name);
        String list = root.has("list") ? root.get("list").getAsString() : "";
        boolean fill = TaskData.LIST_FILL.equals(list);
        boolean locate = "locate".equals(op);
        JsonObject response = new JsonObject();
        response.addProperty("kind", "locations");
        response.addProperty("id", id);
        response.addProperty("list", list);
        response.addProperty("nonce", root.has("nonce") ? root.get("nonce").getAsLong() : 0L);
        JsonArray points = new JsonArray();
        response.add("positions", points);
        String error = null;
        if (task == null || !task.id.equals(id) || (!fill && !TaskData.LIST_BLOCK.equals(list))) {
            error = "任务或材料页已变化，请重新选择。";
        } else if (!task.hasRegion(fill && task.separateRegions()) || !task.index(fill).settled()) {
            error = "请先加载对应仓库，等待清点完成。";
        } else if (!root.has("items") || !root.get("items").isJsonArray()) {
            error = "请先选择材料。";
        } else {
            var allowed = fill ? task.fillRequired : task.required;
            var ignored = fill ? task.fillIgnored : task.ignored;
            var items = new HashSet<String>();
            for (var value : root.getAsJsonArray("items")) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) continue;
                String item = value.getAsString();
                if (allowed.containsKey(item) && !ignored.contains(item)) items.add(item);
            }
            if (locate) {
                for (var pos : task.index(fill).matching(items)) {
                    JsonArray xyz = new JsonArray();
                    xyz.add(pos.getX()); xyz.add(pos.getY()); xyz.add(pos.getZ());
                    points.add(xyz);
                }
            } else {
                long total = 0;
                for (String item : items) total += task.confirmDelivery(list, item, name);
                if (total > 0) {
                    task.contributionsDirty = false;
                    StockpileServer.saveChanges();
                }
                String result = total > 0 ? "已确认交付 " + total + " 件。" : "没有可确认的新入库，或你已交齐所选份额。";
                player.sendSystemMessage(Component.literal("§e[备货板] §r" + result));
            }
        }
        if (locate) {
            if (error != null) response.addProperty("error", error);
            Payloads.sendToPlayer(player, new Payloads.BoardMessage(response.toString()));
        } else if (error != null) player.sendSystemMessage(Component.literal("§e[备货板] §c" + error));
    }
}
