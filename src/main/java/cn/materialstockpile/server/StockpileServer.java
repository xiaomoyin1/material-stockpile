package cn.materialstockpile.server;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.ClientOps;
import cn.materialstockpile.net.ListBatches;
import cn.materialstockpile.net.Payloads;
import cn.materialstockpile.net.MessageParts;
import cn.materialstockpile.util.ItemIds;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * 服务端主逻辑：收报文、改状态、广播。
 *
 * <p>数据模型是「多份任务」：一份投影一个任务，各自有材料和仓库。
 * 每个玩家自己选一份跟进（{@link StockpileState#playerSelection}），
 * 详情只推给他选的那份，任务目录广播给所有人。
 */
public final class StockpileServer {
    private static final StockpileState STATE = new StockpileState();
    private static final BoardPublisher PUBLISHER = new BoardPublisher();
    /** 扫描结果变化的重推节流。 */
    private static final long BROADCAST_THROTTLE_MILLIS = 500L;

    private static MinecraftServer server;
    private static MinecraftServer currentServer;
    private static long lastBroadcastMillis;
    private static int ticks;
    private static final Map<java.util.UUID, MessageParts.Receiver> incoming = new HashMap<>();

    private static final Map<java.util.UUID, MessageParts.Receiver> incomingLists = new HashMap<>();

    private StockpileServer() {
    }

    public static void init() {
        ServerPlayNetworking.registerGlobalReceiver(Payloads.C2S,
                (message, context) -> context.server().execute(() -> handle(message.json(), context.player())));

        ServerPlayNetworking.registerGlobalReceiver(Payloads.TASK_PART,
                (message, context) -> context.server().execute(() -> receivePart(message.part(), context.player(), false)));
        ServerPlayNetworking.registerGlobalReceiver(Payloads.LIST_PART,
                (message, context) -> context.server().execute(() -> receivePart(message.part(), context.player(), true)));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, srv) -> srv.execute(() -> {
            incoming.remove(handler.player.getUUID());
            incomingLists.remove(handler.player.getUUID());
            PUBLISHER.disconnect(handler.player.getUUID());
        }));
        StockpileScanner.registerEvents();
        ServerPlayConnectionEvents.JOIN.register(
                (handler, sender, srv) -> srv.execute(() -> {
                    ensureLoaded(srv);
                    hello(handler.player, null);
                }));

        ServerTickEvents.END_SERVER_TICK.register(StockpileServer::tick);
        ServerLifecycleEvents.SERVER_STOPPING.register(StockpileServer::onStopping);
    }

    public static StockpileState state() {
        return STATE;
    }

    // ------------------------------------------------------------------
    // tick
    // ------------------------------------------------------------------

    private static void ensureLoaded(MinecraftServer srv) {
        // 单机切世界 / 换服务器实例时，静态状态不能跟着串到下一个存档去
        if (currentServer != srv) {
            currentServer = srv;
            server = srv;
            PUBLISHER.clear();
            ticks = 0;
            STATE.reset();
            STATE.load(srv);
            ServerConfig.reload();
            lastBroadcastMillis = 0L;
        }
    }

    private static void tick(MinecraftServer srv) {
        ensureLoaded(srv);

        if ((++ticks % 40) == 0) {
            ServerConfig.maybeReload();
            long now = System.nanoTime();
            incoming.values().removeIf(receiver -> receiver.expired(now));
            incomingLists.values().removeIf(receiver -> receiver.expired(now));
            STATE.flushSelections(srv);
            PUBLISHER.prune();
        }

        StockpileScanner.tick(srv, STATE);

        // 连续交货只在每 10 刻的批次末尾落盘。主动编辑和停服仍立即保存整个存档。
        if (ticks % 10 == 0) {
            boolean deliveries = false;
            for (TaskData task : STATE.tasks.values()) {
                if (task.contributionsDirty) {
                    task.contributionsDirty = false;
                    deliveries = true;
                }
            }
            if (deliveries) STATE.save(srv);
        }

        // 间隔内发生的变化保留到下次广播，所有玩家共用同一任务的序列化结果。
        if (System.currentTimeMillis() - lastBroadcastMillis >= BROADCAST_THROTTLE_MILLIS) {
            for (TaskData task : STATE.tasks.values()) {
                if (task.dirty) {
                    broadcast(true);
                    break;
                }
            }
        }
    }

    private static void onStopping(MinecraftServer srv) {
        incoming.clear();
        incomingLists.clear();
        StockpileScanner.clear();
        PUBLISHER.clear();
        if (STATE.isLoaded()) {
            STATE.save(srv);
        }
        server = currentServer = null;
    }

    // ------------------------------------------------------------------
    // 报文处理
    // ------------------------------------------------------------------

    private enum Channel { SINGLE, TASK, LIST }

    private static void receivePart(MessageParts.Part part, ServerPlayer player, boolean list) {
        if (player == null) return;
        java.util.UUID sender = player.getUUID();
        // 认领不需要编辑任务权限。忽略操作仍在 applyIgnore 校验。
        if (!list && !ServerConfig.canEdit(player)) {
            incoming.remove(sender);
            if (part.offset() == 0) reply(player, "§c你没有权限改备货任务。");
            return;
        }
        var receivers = list ? incomingLists : incoming;
        MessageParts.Receiver receiver = receivers.computeIfAbsent(sender,
                ignored -> new MessageParts.Receiver(MessageParts.REQUEST_BYTES));
        try {
            String json = receiver.accept(part, System.nanoTime());
            if (json != null) handle(json, player, list ? Channel.LIST : Channel.TASK);
        } catch (IllegalArgumentException ex) {
            reply(player, "§c" + ex.getMessage() + "，原任务未修改。");
        } finally {
            if (!receiver.pending()) receivers.remove(sender);
        }
    }

    private static void handle(String json, ServerPlayer player) {
        handle(json, player, Channel.SINGLE);
    }

    private static void handle(String json, ServerPlayer player, Channel channel) {
        if (player == null) {
            return;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                return;
            }
            JsonObject root = parsed.getAsJsonObject();
            String op = stringOr(root, "op", "");
            String id = stringOr(root, "id", "");

            if (channel == Channel.TASK && !ClientOps.TASK.equals(op) && !ClientOps.ADD_FILL.equals(op)) return;
            if (channel == Channel.LIST && !ListBatches.supported(op)
                    && !"locate".equals(op) && !"deliver".equals(op)) return;
            switch (op) {
                case ClientOps.HELLO -> hello(player, root);
                case "locate", "deliver" -> WarehouseActions.handle(op, id, root, player);
                case ClientOps.TASK -> applyTask(root, player);
                case ClientOps.MULTIPLIER -> applyMultiplier(id, root, player);
                case ClientOps.ADD_FILL -> addFill(id, root, player);
                case ClientOps.REGION, ClientOps.PAGE_REGION, ClientOps.CLEAR_REGION -> applyRegion(id, root, player);
                case ClientOps.LOCK_REGION -> applyRegionLock(id, root, player);
                case ClientOps.SELECT -> applySelect(id, player);
                case ClientOps.DELETE -> applyDelete(id, player);
                case ClientOps.CLAIM -> applyClaim(id, root, player);
                case ClientOps.CLAIM_BATCH -> applyClaimBatch(id, root, player);
                case ClientOps.IGNORE -> applyIgnore(id, root, player);
                case ClientOps.REFRESH -> applyRefresh(id, root, player);
                default -> {
                }
            }
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 处理 {} 的请求失败", nameOf(player), t);
        }
    }

    private static void addFill(String id, JsonObject root, ServerPlayer player) {
        TaskData task = STATE.task(id);
        if (task == null || !task.fillRequired.isEmpty() || !ServerConfig.canEdit(player)) return;
        JsonArray items = root.getAsJsonArray("fill");
        if (items == null || items.isEmpty()) return;
        Map<String, Integer> fill = new HashMap<>();
        parseNeeds(items, fill, new LinkedHashSet<>());
        if (fill.isEmpty()) return;
        for (int count : fill.values()) {
            if ((long) count * task.multiplier() > TaskData.MAX_NEED) {
                reply(player, "§c当前倍数下填充物超过单项上限，未更改任务。");
                return;
            }
        }
        fill.forEach((key, count) -> task.fillRequired.put(key, count * task.multiplier()));
        readSamples(root, task);
        task.version++;
        task.editor = nameOf(player);
        task.invalidateScan();
        STATE.save(server);
        broadcastAll();
    }

    private static void applyMultiplier(String id, JsonObject root, ServerPlayer player) {
        if (!ServerConfig.canEdit(player)) {
            reply(player, "§c你没有权限修改备货倍数。");
            return;
        }
        TaskData task = STATE.task(id);
        if (task == null) {
            reply(player, "§c任务不存在，请重新选择。");
            return;
        }
        int factor = ClientOps.parseMultiplier(stringOr(root, "multiplier", ""));
        String error = task.setMultiplier(factor);
        if (error != null) {
            reply(player, "§c" + error);
            return;
        }
        task.editor = nameOf(player);
        STATE.save(server);
        broadcastAll();
        reply(player, "§a已设置「" + task.name + "」×" + factor
                + "，建筑材料 " + ItemIds.count(task.requiredTotal()) + " 个，填充物 "
                + ItemIds.count(task.requiredTotal(TaskData.LIST_FILL)) + " 个。");
    }

    private static void applyTask(JsonObject root, ServerPlayer player) {
        if (!ServerConfig.canEdit(player)) {
            reply(player, "§c你没有权限改备货任务（服务端 config/material_stockpile-server.json）。");
            return;
        }
        if (!root.has("items") || !root.get("items").isJsonArray()) {
            reply(player, "§c提交的任务里没有材料列表。");
            return;
        }

        Map<String, Integer> needs = new HashMap<>();
        Set<String> unknown = new LinkedHashSet<>();
        parseNeeds(root.getAsJsonArray("items"), needs, unknown);

        // 容器填充物是另一套需求（分开认领、分开算缺口）
        Map<String, Integer> fillNeeds = new HashMap<>();
        if (root.has("fill") && root.get("fill").isJsonArray()) {
            parseNeeds(root.getAsJsonArray("fill"), fillNeeds, unknown);
        }

        if (needs.isEmpty()) {
            reply(player, "§c没有解析到有效材料（投影材料列表是空的？先在 Litematica 里打开一次材料列表）。");
            return;
        }

        String id = stringOr(root, "id", "").trim();
        if (id.length() > 64) {
            reply(player, "§c投影标识过长。");
            return;
        }
        int suggested = ClientOps.parseMultiplier(stringOr(root, "multiplier", "1"));
        TaskData task = STATE.task(id);
        boolean creating = task == null;
        if (creating) task = new TaskData();
        String error = task.importNeeds(needs, fillNeeds, suggested);
        if (error != null) {
            reply(player, "§c" + error);
            return;
        }
        if (creating) STATE.addTask(id, task);
        readSamples(root, task);
        task.name = stringOr(root, "name", "");
        if (task.name.length() > 64) {
            task.name = task.name.substring(0, 64);
        }
        task.fileName = stringOr(root, "file", "");
        if (task.fileName.length() > 96) {
            task.fileName = task.fileName.substring(0, 96);
        }
        task.editor = nameOf(player);

        // 提交者自动切换到这份任务，省一次点击
        STATE.select(nameOf(player), task.id);
        STATE.save(server);
        broadcastAll();

        String suffix = unknown.isEmpty() ? "" : "，忽略了 " + unknown.size() + " 个本服不存在的物品";
        reply(player, String.format("§a已保存任务：§f%s ×%d§a，共需 %s 种材料（建筑 %s 种，填充 %s 种），合计 %s 个%s。",
                task.name.isBlank() ? "未命名投影" : task.name, task.multiplier(),
                ItemIds.count(task.totalRequiredKinds()), ItemIds.count(task.requiredCount()),
                ItemIds.count(task.requiredCount(TaskData.LIST_FILL)),
                ItemIds.count(task.requiredTotal() + task.requiredTotal(TaskData.LIST_FILL)), suffix));
    }

    /** 解析 {@code [[物品id, 数量], ...]} 这类需求数组，越界/未知物品都跳过。 */
    private static void parseNeeds(JsonArray array, Map<String, Integer> out, Set<String> unknown) {
        if (array == null) {
            return;
        }
        for (JsonElement element : array) {
            if (!element.isJsonArray()) {
                continue;
            }
            JsonArray entry = element.getAsJsonArray();
            if (entry.size() < 2) {
                continue;
            }
            String itemId = entry.get(0).getAsString();
            int need;
            try {
                need = entry.get(1).getAsInt();
            } catch (Throwable t) {
                continue;
            }
            if (need <= 0) {
                continue;
            }
            if (ItemIds.item(itemId) == null) {
                unknown.add(itemId);
                continue;
            }
            out.merge(itemId, need, (a, b) -> (int) Math.min((long) a + b, Integer.MAX_VALUE));
        }
    }

    private static void readSamples(JsonObject root, TaskData task) {
        // 填充物样本（只有装了东西的潜影盒才有），用来画带内容物的图标
        task.fillSamples.clear();
        if (root.has("fillSamples") && root.get("fillSamples").isJsonObject()) {
            int sampleBudget = 12000;
            int sampleUsed = 0;
            for (Map.Entry<String, JsonElement> entry
                    : root.getAsJsonObject("fillSamples").entrySet()) {
                if (!task.fillRequired.containsKey(entry.getKey())) {
                    continue;
                }
                try {
                    String snbt = entry.getValue().getAsString();
                    if (snbt.length() > 16000 || sampleUsed + snbt.length() > sampleBudget) {
                        continue;
                    }
                    sampleUsed += snbt.length();
                    task.fillSamples.put(entry.getKey(), snbt);
                } catch (Throwable ignored) {
                    // 坏样本丢掉
                }
            }
        }
    }

    private static void applyRegionLock(String id, JsonObject root, ServerPlayer player) {
        TaskData task = STATE.task(id);
        String name = nameOf(player);
        if (task == null || task != STATE.selectedTask(name)) {
            reply(player, "§c请先选中要操作的任务。");
            return;
        }
        boolean operator = server != null && server.getPlayerList().isOp(player.nameAndId());
        boolean locking = root.has("lock") && root.get("lock").isJsonPrimitive() && root.get("lock").getAsBoolean();
        if (!ServerConfig.canEdit(player) && (locking || !operator)) {
            reply(player, "§c你没有仓库编辑权限。");
            return;
        }
        String error = task.changeLock(root, player.getUUID(), name, operator);
        if (error != null) {
            reply(player, "§c" + error);
            return;
        }
        task.editor = name;
        saveChanges();
        String label = !task.separateRegions() ? "共享仓库" : TaskData.isFillList(listOf(root)) ? "容器仓库" : "建筑仓库";
        reply(player, "§a" + label + (locking ? "绑定已锁定，仍可正常存取材料。" : "已解锁，原绑定已保留。"));
    }

    private static void applyRegion(String id, JsonObject root, ServerPlayer player) {
        if (!ServerConfig.canEdit(player)) {
            reply(player, "§c你没有权限改仓库区域。");
            return;
        }
        TaskData task = STATE.task(id);
        if (task == null) {
            reply(player, "§c这份投影还没有备货任务，先点「从投影建任务」。");
            return;
        }

        String op = stringOr(root, "op", "");
        boolean legacy = ClientOps.REGION.equals(op);
        String list = stringOr(root, "list", "");
        if (legacy && task.hasLockedRegion()) {
            reply(player, "§c仓库绑定已锁定，请先在新版备货板解锁。");
            return;
        }
        if (legacy && task.separateRegions()) {
            reply(player, "§c该任务已分仓，请更新客户端到 2.44.7 或更高版本再设置。");
            return;
        }
        if (!legacy && !ClientOps.LIST_BLOCK.equals(list) && !ClientOps.LIST_FILL.equals(list)) {
            reply(player,"§c没有指定仓库所属的材料页。");
            return;
        }
        boolean fill = ClientOps.LIST_FILL.equals(list);
        String label = fill ? "容器仓库" : "建筑仓库";
        if (ClientOps.CLEAR_REGION.equals(op)) {
            String error = task.clearRegion(list);
            if (error != null) {
                reply(player, "§c" + error);
                return;
            }
            task.editor = nameOf(player);
            STATE.save(server);
            broadcastAll();
            reply(player, "§a已解除" + label + "绑定。箱子和认领记录保留。");
            return;
        }

        String dim = stringOr(root, "dim", "");
        ServerLevel level = StockpileScanner.resolveLevel(server, dim);
        if (level == null) {
            reply(player, "§c不认识的维度：" + dim);
            return;
        }
        if (!root.has("box") || !root.get("box").isJsonArray()) {
            reply(player, "§c缺少框选坐标。");
            return;
        }
        JsonArray boxArray = root.getAsJsonArray("box");
        if (boxArray.size() < 6) {
            reply(player, "§c框选坐标不完整。");
            return;
        }
        int[] box = new int[6];
        for (int i = 0; i < 6; i++) {
            box[i] = boxArray.get(i).getAsInt();
        }

        String error = null;
        long before = task.version;
        if (legacy) {
            if (!task.applyRegion(dim, box, StockpileScanner.MAX_VOLUME)) error = "选区太大，请缩小范围。";
        } else if (root.has("lockAfterBind") && root.get("lockAfterBind").getAsBoolean()) {
            error = task.bindAndLock(list, dim, box, player.getUUID(), nameOf(player));
        } else {
            error = task.bindRegion(list, dim, box);
        }
        if (error != null) {
            reply(player, "§c" + error);
            return;
        }
        if (task.version == before) {
            reply(player, "§a已绑定该区域。");
            return;
        }
        task.editor = nameOf(player);
        STATE.save(server);
        broadcastAll();
        int[] bounds = task.regionBox(fill);
        if (!task.separateRegions()) label = "共享仓库";
        if (!task.lockOwner(fill).isEmpty()) label += "（已锁定）";
        reply(player, String.format("§a「%s」%s已设为 §f%d ~ %d, %d ~ %d, %d ~ %d§a（%s 格）",
                task.name.isBlank() ? "未命名投影" : task.name, label,
                bounds[0], bounds[3], bounds[1], bounds[4], bounds[2], bounds[5],
                ItemIds.count(TaskData.volumeOf(bounds))));
    }

    /** 忽略 / 取消忽略若干材料：只影响这份任务的需求统计和 HUD 显示。 */
    private static void applyIgnore(String id, JsonObject root, ServerPlayer player) {
        if (!ServerConfig.canEdit(player)) {
            reply(player, "§c你没有权限改这份任务。");
            return;
        }
        TaskData task = STATE.task(id);
        if (task == null) {
            reply(player, "§c这份任务已经不在了。");
            return;
        }
        boolean on = root.has("on") && root.get("on").getAsBoolean();
        int changed = 0;
        String list = listOf(root);
        if (root.has("items") && root.get("items").isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray("items")) {
                if (element.isJsonNull()) {
                    continue;
                }
                if (task.setIgnored(list, element.getAsString(), on)) {
                    changed++;
                }
            }
        }
        if (changed == 0) {
            return;
        }
        STATE.save(server);
        broadcastAll();
        reply(player, String.format("§a已%s %d 项材料", on ? "忽略" : "取消忽略", changed));
    }

    /** 重新清点这份任务的仓库。 */
    private static void applyRefresh(String id, JsonObject root, ServerPlayer player) {
        TaskData task = STATE.task(id);
        if (task == null) {
            reply(player, "§c这份任务已经不在了。");
            return;
        }
        if (root.has("list")) {
            task.refreshRegion(TaskData.isFillList(listOf(root)));
        } else {
            task.refreshRegion(false);
            if (task.hasRegion(true)) task.refreshRegion(true);
        }
        task.dirty = true;
        PUBLISHER.push(player.getUUID(), STATE, STATE.selectedTask(nameOf(player)), true, json -> send(player, json));
    }

    private static void applySelect(String id, ServerPlayer player) {
        STATE.select(nameOf(player), id);
        PUBLISHER.select(player.getUUID(), STATE.selectedTask(nameOf(player)), json -> send(player, json));
    }

    private static void applyDelete(String id, ServerPlayer player) {
        if (!ServerConfig.canEdit(player)) {
            reply(player, "§c你没有权限删除任务。");
            return;
        }
        TaskData task = STATE.task(id);
        if (task == null) {
            reply(player, "§c没有这份任务。");
            return;
        }
        String name = task.name.isBlank() ? "未命名投影" : task.name;
        if (!STATE.removeTask(id)) {
            reply(player, "§c该任务有已锁定的仓库，请先解锁再删除。");
            return;
        }
        STATE.save(server);
        broadcastAll();
        reply(player, "§7已删除任务「" + name + "」。");
    }

    private static void applyClaim(String id, JsonObject root, ServerPlayer player) {
        TaskData task = STATE.task(id);
        if (task == null) {
            reply(player, "§c没有这份任务。");
            return;
        }
        String itemId = stringOr(root, "item", "");
        int amount = root.has("amount") ? root.get("amount").getAsInt() : 0;
        String error = task.setClaim(listOf(root), itemId, nameOf(player), amount);
        if (error != null) {
            reply(player, "§c" + error);
            return;
        }
        STATE.save(server);
        broadcastAll();
        // 成功不刷聊天栏：界面上数字会立刻变
    }

    public record ClaimResult(int applied, String firstError) {}

    /** 对完整请求逐项校验，失败的条目不会阻止靠后的材料。 */
    public static ClaimResult applyClaims(TaskData task, String list, String player, JsonArray items) {
        int applied = 0;
        String firstError = null;
        for (JsonElement element : items) {
            if (!element.isJsonArray()) continue;
            JsonArray pair = element.getAsJsonArray();
            if (pair.size() < 2 || !pair.get(0).isJsonPrimitive() || !pair.get(1).isJsonPrimitive()) continue;
            int amount;
            try {
                amount = pair.get(1).getAsInt();
            } catch (NumberFormatException e) {
                if (firstError == null) firstError = "认领数量无效";
                continue;
            }
            String error = task.setClaim(list, pair.get(0).getAsString(), player, amount);
            if (error == null) applied++;
            else if (firstError == null) firstError = error;
        }
        return new ClaimResult(applied, firstError);
    }

    /**
     * 一次认领多种材料：逐项套用，最后只落盘一次、广播一次。
     *
     * <p>某一项失败（比如超额）不影响其它项，但会把第一条错误回给玩家。
     */
    private static void applyClaimBatch(String id, JsonObject root, ServerPlayer player) {
        TaskData task = STATE.task(id);
        if (task == null) {
            reply(player, "§c没有这份任务。");
            return;
        }
        if (!root.has("items") || !root.get("items").isJsonArray()) {
            return;
        }

        var result = applyClaims(task, listOf(root), nameOf(player), root.getAsJsonArray("items"));
        int applied = result.applied();
        String firstError = result.firstError();
        if (applied > 0) {
            STATE.save(server);
            broadcastAll();
        }
        if (firstError != null) {
            reply(player, "§c" + firstError + (applied > 0 ? "（其余 " + applied + " 项已提交）" : ""));
        }
    }


    // ------------------------------------------------------------------
    // 下发
    // ------------------------------------------------------------------

    private static void hello(ServerPlayer player, JsonObject request) {
        if (player == null || server == null) return;
        PUBLISHER.hello(player.getUUID(), STATE, STATE.selectedTask(nameOf(player)), request, json -> send(player, json));
    }

    public static void saveChanges() {
        STATE.save(server);
        broadcastAll();
    }

    /** 任务目录广播给所有人，详情只发给各自选中的那份。 */
    private static void broadcastAll() {
        broadcast(false);
    }

    /** 扫描只检查发生变化的任务；其它操作也要检查玩家的任务是否已经切换。 */
    public static boolean shouldSendDetail(TaskData selected, boolean scanOnly) {
        return !scanOnly || (selected != null && selected.dirty);
    }

    private static void broadcast(boolean scanOnly) {
        if (server == null) {
            return;
        }
        lastBroadcastMillis = System.currentTimeMillis();
        PUBLISHER.updateCatalogue(STATE);
        List<ServerPlayer> players = new ArrayList<>(server.getPlayerList().getPlayers());
        for (ServerPlayer player : players) {
            TaskData selected = STATE.selectedTask(nameOf(player));
            PUBLISHER.push(player.getUUID(), STATE, selected,
                    shouldSendDetail(selected, scanOnly), json -> send(player, json));
        }
        PUBLISHER.prune();
        for (TaskData task : STATE.tasks.values()) task.dirty = false;
    }

    private static void send(ServerPlayer player, String json) {
        Payloads.sendToPlayer(player, new Payloads.BoardMessage(json));
    }

    private static void reply(ServerPlayer player, String text) {
        player.sendSystemMessage(Component.literal("§e[备货板] §r" + text));
    }

    /** 报文里的 list 字段：block（默认）/ fill。 */
    private static String listOf(JsonObject root) {
        String list = stringOr(root, "list", "");
        return TaskData.LIST_FILL.equals(list) ? TaskData.LIST_FILL : TaskData.LIST_BLOCK;
    }

    static String nameOf(ServerPlayer player) {
        return player == null ? "" : player.getName().getString();
    }

    private static String stringOr(JsonObject root, String key, String fallback) {
        try {
            return root.has(key) ? root.get(key).getAsString() : fallback;
        } catch (Throwable t) {
            return fallback;
        }
    }
}
