package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.net.BoardSync;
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
    private record View(Board board, Board.Summary summary) {
        View(Board board) {
            this(board, board.summary());
        }
    }
    // 小型和常规任务重复同步时直接比对原文。超长清单不额外保留整份 JSON。
    private static final int MAX_CACHED_CHARS = 512 * 1024;
    private static String lastBoardJson;
    private static long revision, catalogueRevision;
    private static boolean recovering;
    private static Board warehouse = new Board();
    private static volatile View view = new View(warehouse);
    private static java.util.Map<String, Integer> lastCarried = java.util.Map.of();
    private static int inventoryVersion;
    private static boolean inventoryEnabled;
    private static CarriedInventory carriedInventory = new CarriedInventory(warehouse, "");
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

    static String hello() {
        return ClientOps.hello(selectedId, revision, catalogueRevision);
    }

    /** 主线程处理已重组的整条消息。 */
    public static void accept(String json) {
        try {
            if (json == null) return;
            if (json.equals(lastBoardJson)) {
                refreshCarried(true);
                receivedAtMillis = System.currentTimeMillis();
                return;
            }
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            String kind = root.has("kind") ? root.get("kind").getAsString() : "board";
            if ("locations".equals(kind)) {
                WarehouseHighlight.accept(root);
                return;
            } else if ("tasks".equals(kind)) {
                long rev = root.has("rev") ? root.get("rev").getAsLong() : 0;
                if (rev > 0 && rev < catalogueRevision) return;
                tasks = TaskList.fromJsonObject(root);
                catalogueRevision = rev;
            } else if ("board".equals(kind) || "delta".equals(kind)) {
                boolean patch = "delta".equals(kind);
                long rev = root.has("rev") ? root.get("rev").getAsLong() : 0;
                // 任务被删除时可能回落到另一份较早生成的快照。版本只能在同一任务内比较。
                if (rev > 0 && rev < revision && root.has("id")
                        && selectedId.equals(root.get("id").getAsString())) return;
                if (patch && rev == revision && revision > 0) return;
                Board parsed;
                try {
                    parsed = patch ? BoardSync.apply(warehouse, revision, root) : Board.fromJsonObject(root);
                } catch (RuntimeException invalid) {
                    // 丢包后保留上一次完整显示，主动补发一次。定时握手也会重试。
                    if (patch && !recovering) {
                        recovering = true;
                        revision = 0;
                        lastBoardJson = null;
                        NetRoute.send(hello());
                    }
                    return;
                }
                warehouse = parsed;
                // 认领、撤销、忽略或仓库库存变化都要更新，即使背包没有变化。
                carriedInventory = new CarriedInventory(parsed, playerName());
                refreshCarried(true, true);
                selectedId = parsed.id == null ? "" : parsed.id;
                revision = rev;
                recovering = false;
                lastBoardJson = !patch && json.length() <= MAX_CACHED_CHARS ? json : null;
            } else if (!"current".equals(kind)) {
                return;
            }
            receivedAtMillis = System.currentTimeMillis();
        } catch (RuntimeException ignored) {
            // 坏报文直接忽略，绝不让渲染线程崩
        }
    }

    /** 背包变化仅影响当前玩家，无需等待下一次服务器广播。 */
    static void refreshCarried(boolean periodic) {
        if (!warehouse.isEmpty()) refreshCarried(periodic, false);
    }

    private static String playerName() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        return mc == null || mc.player == null ? "" : mc.player.getName().getString();
    }

    private static void refreshCarried(boolean periodic, boolean force) {
        String me = playerName();
        if (!me.equals(carriedInventory.player())) {
            carriedInventory = new CarriedInventory(warehouse, me);
            force = true;
        }
        boolean enabled = !carriedInventory.isEmpty() && ClientConfig.get().countCarried;
        if (!enabled) {
            if (force || inventoryEnabled) {
                lastCarried = java.util.Map.of();
                view = new View(warehouse);
            }
            inventoryEnabled = false;
            return;
        }

        // 不遍历在线玩家。只有本地玩家在当前任务有未完成的认领时才访问背包。
        var inventory = net.minecraft.client.Minecraft.getInstance().player.getInventory();
        int version = inventory.getTimesChanged();
        if (!force && inventoryEnabled && !periodic && version == inventoryVersion) return;
        inventoryEnabled = true;
        inventoryVersion = version;
        var counts = carriedInventory.countForDisplay(inventory);
        if (force || !lastCarried.equals(counts)) {
            lastCarried = counts;
            view = new View(warehouse.displayWithCarried(me, counts));
        }
    }

    public static boolean serverSeen() {
        return serverSeen;
    }

    static java.util.Map<String, Integer> warehouseTargets() {
        return cn.materialstockpile.util.CollectDemand.warehouseTargets(warehouse);
    }

    public static TaskList tasks() {
        return tasks;
    }

    public static Board board() {
        return view.board();
    }

    static Board.KindCounts kinds(Board board) {
        return summary(board).kinds();
    }

    static Board.Summary summary(Board board) {
        View current = view;
        return current.board() == board ? current.summary() : board.summary();
    }

    public static String selectedId() {
        return selectedId;
    }

    private static void resetBoard() {
        revision = 0;
        recovering = false;
        lastBoardJson = null;
        inventoryEnabled = false;
        warehouse = new Board();
        carriedInventory = new CarriedInventory(warehouse, "");
        view = new View(warehouse);
        lastCarried = java.util.Map.of();
        HudFillIcons.clear();
    }

    /** 选一份任务：本地先切，再告诉服务端（服务端会把详情推回来）。 */
    public static void select(String taskId) {
        selectedId = taskId == null ? "" : taskId;
        resetBoard();
        if (!selectedId.isBlank()) NetRoute.send(ClientOps.select(selectedId));
    }

    public static void clear() {
        catalogueRevision = 0;
        fillPages.clear();
        tasks = new TaskList();
        resetBoard();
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
