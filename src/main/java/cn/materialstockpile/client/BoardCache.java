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
    // 只在快照或背包变化时统计一次。备货板和 HUD 共用同一份结果。
    private record View(Board board, Board.KindCounts kinds) {
        View(Board board) {
            this(board, board.kindCounts());
        }
    }
    private static Board warehouse = new Board();
    private static volatile View view = new View(warehouse);
    private static java.util.Map<String, Integer> lastCarried = java.util.Map.of();
    private static int inventoryVersion;
    private static boolean inventoryEnabled;
    private static CarriedInventory carriedInventory = new CarriedInventory(warehouse);
    private static volatile java.util.Map<String, Integer> warehouseTargets = java.util.Map.of();
    private static volatile String selectedId = "";
    // 按任务记住这个客户端最后打开的页。断开连接时清空，不改变其他玩家的 HUD。
    private static final java.util.Set<String> fillPages = new java.util.HashSet<>();

    static boolean fillPageSelected() {
        return fillPages.contains(selectedId);
    }

    static void setFillPage(boolean fill) {
        if (selectedId.isBlank()) return;
        if (fill) fillPages.add(selectedId);
        else fillPages.remove(selectedId);
    }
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
                carriedInventory = new CarriedInventory(parsed);
                inventoryEnabled = ClientConfig.get().countCarried;
                lastCarried = inventoryEnabled && !parsed.isEmpty() ? carriedCounts() : java.util.Map.of();
                view = new View(parsed.displayWithCarried(lastCarried));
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
        if (enabled == inventoryEnabled && (!enabled || (!periodic && version == inventoryVersion))) return;
        inventoryEnabled = enabled;
        inventoryVersion = version;
        var counts = enabled ? carriedCounts() : java.util.Map.<String, Integer>of();
        if (!lastCarried.equals(counts)) {
            lastCarried = counts;
            view = new View(warehouse.displayWithCarried(counts));
        }
    }

    public static boolean serverSeen() {
        return serverSeen;
    }

    private static java.util.Map<String, Integer> carriedCounts() {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        return player == null ? java.util.Map.of() : carriedInventory.count(player.getInventory());
    }

    static java.util.Map<String, Integer> warehouseTargets() {
        return warehouseTargets;
    }

    public static TaskList tasks() {
        return tasks;
    }

    public static Board board() {
        return view.board();
    }

    static Board.KindCounts kinds(Board board) {
        View current = view;
        return current.board() == board ? current.kinds() : board.kindCounts();
    }

    public static String selectedId() {
        return selectedId;
    }

    /** 选一份任务：本地先切，再告诉服务端（服务端会把详情推回来）。 */
    public static void select(String taskId) {
        selectedId = taskId == null ? "" : taskId;
        warehouse = new Board();
        carriedInventory = new CarriedInventory(warehouse);
        view = new View(warehouse);
        lastCarried = java.util.Map.of();
        warehouseTargets = java.util.Map.of();
        if (!selectedId.isBlank()) {
            NetRoute.send(ClientOps.select(selectedId));
        }
    }

    public static void clear() {
        fillPages.clear();
        tasks = new TaskList();
        warehouse = new Board();
        carriedInventory = new CarriedInventory(warehouse);
        view = new View(warehouse);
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
        return !board().isEmpty();
    }
}
