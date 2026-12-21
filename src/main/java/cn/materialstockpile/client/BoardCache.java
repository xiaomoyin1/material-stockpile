package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.net.ClientOps;
import cn.materialstockpile.net.TaskList;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * 客户端缓存：任务目录（所有人一样）+ 自己选中的那份任务的详情。
 *
 * <p>服务端两种报文共用一条通道，用 JSON 里的 {@code kind} 区分：
 * {@code tasks} 是目录，{@code board} 是某一任务的详情。
 */
public final class BoardCache {
    private static volatile TaskList tasks = new TaskList();
    private static volatile Board board = new Board();
    private static Board warehouse = board;
    private static java.util.Map<String, Integer> lastCarried = java.util.Map.of();
    private static int inventoryVersion;
    private static volatile java.util.Map<String, Integer> warehouseTargets = java.util.Map.of();
    private static volatile String selectedId = "";
    private static volatile long receivedAtMillis;
    /** 本会话有没有收到过服务端的报文：收到过就说明服务端装了模组，不该走本地模式。 */
    private static volatile boolean serverSeen;

    private BoardCache() {
    }

    /** 服务端推来的数据（走网络的）。 */
    public static void acceptFromServer(String json) {
        serverSeen = true;
        accept(json);
    }

    /** 本地模式自己塞进来的数据。 */
    public static void accept(String json) {
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            String kind = root.has("kind") ? root.get("kind").getAsString() : "board";
            if ("tasks".equals(kind)) {
                tasks = TaskList.fromJson(json);
            } else {
                Board parsed = Board.fromJson(json);
                var targets = cn.materialstockpile.util.CollectDemand.warehouseTargets(parsed);
                warehouse = parsed;
                warehouseTargets = targets;
                lastCarried = ClientConfig.get().countCarried && !parsed.isEmpty() ? carriedCounts() : java.util.Map.of();
                board = parsed.withCarried(lastCarried);
                selectedId = parsed.id == null ? "" : parsed.id;
            }
            receivedAtMillis = System.currentTimeMillis();
        } catch (Throwable ignored) {
            // 坏报文直接忽略，绝不让渲染线程崩
        }
    }

    /** 背包变化仅影响当前玩家，无需等待下一次服务器广播。 */
    static void refreshCarried(int version, boolean periodic) {
        if (warehouse.isEmpty()) return;
        boolean enabled = ClientConfig.get().countCarried;
        if (enabled && !periodic && version == inventoryVersion) return;
        inventoryVersion = version;
        var counts = enabled ? carriedCounts() : java.util.Map.<String, Integer>of();
        if (!lastCarried.equals(counts)) {
            lastCarried = counts;
            board = warehouse.withCarried(counts);
        }
    }

    public static boolean serverSeen() {
        return serverSeen;
    }

    /** 玩家背包里各类材料的数量（合并时按 id 取，多余的会被忽略）。 */
    private static java.util.Map<String, Integer> carriedCounts() {
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (minecraft.player == null) {
            return counts;
        }
        var inventory = minecraft.player.getInventory();
        int size = inventory.getContainerSize();
        for (int slot = 0; slot < size; slot++) {
            net.minecraft.world.item.ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            // 用同一个计数器，潜影盒 / 收纳袋里的东西也算（深度上限 3）
            cn.materialstockpile.server.ContainerCounter.addStack(stack, counts, null, 0);
        }
        return counts;
    }

    static java.util.Map<String, Integer> warehouseTargets() {
        return warehouseTargets;
    }

    public static TaskList tasks() {
        return tasks;
    }

    public static Board board() {
        return board;
    }

    public static String selectedId() {
        return selectedId;
    }

    /** 选一份任务：本地先切，再告诉服务端（服务端会把详情推回来）。 */
    public static void select(String taskId) {
        selectedId = taskId == null ? "" : taskId;
        board = new Board();
        warehouse = board;
        lastCarried = java.util.Map.of();
        warehouseTargets = java.util.Map.of();
        if (!selectedId.isBlank()) {
            NetRoute.send(ClientOps.select(selectedId));
        }
    }

    public static void clear() {
        tasks = new TaskList();
        board = new Board();
        warehouse = board;
        lastCarried = java.util.Map.of();
        warehouseTargets = java.util.Map.of();
        selectedId = "";
        receivedAtMillis = 0L;
        serverSeen = false;
    }

    /** 距离上次收到推送过了多少秒，没收到过返回 -1。 */
    public static int ageSeconds() {
        long received = receivedAtMillis;
        if (received <= 0L) {
            return -1;
        }
        return (int) Math.max(0L, (System.currentTimeMillis() - received) / 1000L);
    }

    public static boolean hasBoard() {
        return !board.isEmpty();
    }
}
