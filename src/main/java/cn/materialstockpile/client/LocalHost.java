package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.Board;
import cn.materialstockpile.net.ClientOps;
import cn.materialstockpile.net.Payloads;
import cn.materialstockpile.server.ContainerCounter;
import cn.materialstockpile.server.StockpileScanner;
import cn.materialstockpile.server.StockpileState;
import cn.materialstockpile.server.TaskData;
import cn.materialstockpile.util.WorldKey;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fi.dy.masa.litematica.data.EntityDataManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * 本地模式：**没装服务端版**时，客户端自己当服务端。
 *
 * <p>服务端那套逻辑（任务表、认领、清点）本来就是纯 Java，这里直接复用
 * {@link StockpileState} / {@link TaskData} / {@link StockpileScanner}，
 * 只把「从网络收发」换成「本地调用 + 直接塞进 {@link BoardCache}」，
 * 所以界面和 HUD 一行都不用改。
 *
 * <p>仓库数据从哪来，按优先级：
 * <ol>
 *   <li><b>单机 / 本地开服</b>：本机就有服务端，直接把箱子扫一遍；</li>
 *   <li><b>服务器装了 Servux</b>：借 Litematica 的实体数据同步去查方块实体 NBT，
 *       客户端也能读到箱子里的东西（需要在 Litematica 里开着「实体数据同步」）；</li>
 *   <li><b>什么都没有</b>：读不到箱子就什么都不统计（<b>背包里的材料不算仓库库存</b>）。</li>
 * </ol>
 */
public final class LocalHost {
    private static final StockpileState STATE = new StockpileState();
    private static final int SCAN_INTERVAL_TICKS = 10;
    private static final int PUSH_INTERVAL_TICKS = 20;
    /** 联机读箱子时每 tick 最多查多少格（Servux 是逐个方块请求，别一口气排太多）。 */
    private static final int REMOTE_SCAN_BUDGET = 256;
    private static final String DIR_NAME = "material-stockpile";

    private static boolean loaded;
    private static String worldKey = "";
    private static int ticks;
    private static long lastPushed = -1L;
    private static boolean metadataRequested;
    private static boolean warnedServux;

    private LocalHost() {
    }

    /** 当前是不是该走本地模式：在世界里、没收到过服务端推送、也发不出去。 */
    public static boolean active() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return false;
        }
        if (BoardCache.serverSeen()) {
            return false;
        }
        return !Payloads.canTalkToServer();
    }

    /** 本地模式能不能读到仓库箱子（单机可以；联机要服务端装了 Servux）。 */
    public static boolean readsContainers() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getSingleplayerServer() != null) {
            return true;
        }
        return servuxAvailable();
    }

    /** 服务端有没有 Servux（或者自己是不是 OP，能走原版 NBT 查询）。 */
    private static boolean servuxAvailable() {
        if (!ModPresence.litematica()) {
            return false;
        }
        try {
            EntityDataManager manager = EntityDataManager.getInstance();
            return manager.hasServuxServer() || manager.isBackupEnabled();
        } catch (Throwable t) {
            return false;
        }
    }

    public static String worldKey(Minecraft minecraft) {
        MinecraftServer server = minecraft.getSingleplayerServer();
        String levelName = null;
        if (server != null) {
            try {
                levelName = server.getWorldData().getLevelName();
            } catch (Throwable ignored) {
                levelName = null;
            }
        }
        ServerData current = minecraft.getCurrentServer();
        String address = current == null ? null : current.ip;
        return WorldKey.describe(levelName, address);
    }

    public static void onTick(Minecraft minecraft) {
        if (!active()) {
            return;
        }
        ticks++;
        ensureLoaded();
        if (lastPushed < 0L) {
            push();
            return;
        }
        if (minecraft.getSingleplayerServer() != null) {
            if ((ticks % SCAN_INTERVAL_TICKS) == 0) {
                scanSingleplayer(minecraft);
            }
        } else {
            // 联机：Servux 是逐格请求回来的，扫得勤一点数据才跟得上
            scanRemote(minecraft);
        }
        if ((ticks % PUSH_INTERVAL_TICKS) == 0) {
            push();
        }
    }

    /** 世界变了（或第一次进）就换一份本地存档。 */
    private static void ensureLoaded() {
        Minecraft minecraft = Minecraft.getInstance();
        String key = worldKey(minecraft);
        if (!loaded || !key.equals(worldKey)) {
            load(key);
        }
    }

    /** 退出世界时把本地任务落盘。 */
    public static void onDisconnect() {
        if (loaded) {
            save();
        }
        loaded = false;
        lastPushed = -1L;
        metadataRequested = false;
        warnedServux = false;
    }

    // ------------------------------------------------------------------
    // 上行请求（和网络模式同一套 JSON）
    // ------------------------------------------------------------------

    /** @return 本地模式下处理掉了就返回 true（调用方不必再走网络） */
    public static boolean handle(String json) {
        if (!active()) {
            return false;
        }
        ensureLoaded();
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            String op = root.has("op") ? root.get("op").getAsString() : "";
            String id = string(root, "id");
            String player = playerName();

            switch (op) {
                case ClientOps.HELLO -> push();
                case ClientOps.TASK -> applyTask(root, id, player);
                case ClientOps.REGION -> applyRegion(root, id, player);
                case ClientOps.SELECT -> {
                    STATE.select(player, id);
                    push();
                }
                case ClientOps.DELETE -> {
                    STATE.removeTask(id);
                    save();
                    push();
                }
                case ClientOps.CLAIM -> applyClaims(root, id, player, false);
                case ClientOps.CLAIM_BATCH -> applyClaims(root, id, player, true);
                case ClientOps.IGNORE -> applyIgnore(root, id);
                case ClientOps.REFRESH -> {
                    TaskData task = STATE.task(id);
                    if (task != null) {
                        task.invalidateScan();
                    }
                    push();
                }
                default -> {
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 本地模式处理请求失败：{}", json, t);
            return true;
        }
    }

    private static void applyTask(JsonObject root, String id, String player) {
        if (id.isBlank()) {
            return;
        }
        TaskData task = STATE.ensureTask(id);
        task.name = string(root, "name");
        task.fileName = string(root, "file");
        task.required.clear();
        if (root.has("items") && root.get("items").isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray("items")) {
                if (!element.isJsonArray()) {
                    continue;
                }
                JsonArray pair = element.getAsJsonArray();
                if (pair.size() < 2) {
                    continue;
                }
                String itemId = pair.get(0).getAsString();
                int need = pair.get(1).getAsInt();
                if (need > 0) {
                    task.required.put(itemId, need);
                }
            }
        }
        if (!player.isBlank()) {
            task.editor = player;
        }
        task.invalidateScan();
        STATE.select(player, id);
        save();
        push();
    }

    private static void applyRegion(JsonObject root, String id, String player) {
        TaskData task = STATE.task(id);
        if (task == null) {
            say("这份任务已经不在了");
            return;
        }
        int[] box = readBox(root);
        if (box == null) {
            say("框选坐标不完整，重新用 Litematica 选区框一遍");
            return;
        }
        // 和服务端同一份校验：0 格 / 超过上限都不算设成功
        if (!task.applyRegion(string(root, "dim"), box, StockpileScanner.MAX_VOLUME)) {
            long volume = task.boxVolume();
            say(volume <= 0
                    ? "选区块大小为 0，请重新框"
                    : "选区太大（" + volume + " 格，上限 " + StockpileScanner.MAX_VOLUME + "），只框放材料的箱子就行");
            return;
        }
        if (!player.isBlank()) {
            task.editor = player;
        }
        save();
        push();
    }

    private static int[] readBox(JsonObject root) {
        if (!root.has("box") || !root.get("box").isJsonArray()) {
            return null;
        }
        JsonArray array = root.getAsJsonArray("box");
        if (array.size() < 6) {
            return null;
        }
        int[] box = new int[6];
        for (int i = 0; i < 6; i++) {
            box[i] = array.get(i).getAsInt();
        }
        return box;
    }

    /** 忽略 / 取消忽略若干材料（本地模式）。 */
    private static void applyIgnore(JsonObject root, String id) {
        TaskData task = STATE.task(id);
        if (task == null) {
            say("这份任务已经不在了");
            return;
        }
        boolean on = root.has("on") && root.get("on").getAsBoolean();
        int changed = 0;
        if (root.has("items") && root.get("items").isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray("items")) {
                if (!element.isJsonNull() && task.setIgnored(element.getAsString(), on)) {
                    changed++;
                }
            }
        }
        if (changed > 0) {
            save();
            push();
        }
    }

    private static void applyClaims(JsonObject root, String id, String player, boolean batch) {
        TaskData task = STATE.task(id);
        if (task == null) {
            say("这份任务已经不在了");
            return;
        }
        String firstError = null;
        int applied = 0;
        if (batch) {
            if (root.has("items") && root.get("items").isJsonArray()) {
                for (JsonElement element : root.getAsJsonArray("items")) {
                    if (!element.isJsonArray()) {
                        continue;
                    }
                    JsonArray pair = element.getAsJsonArray();
                    if (pair.size() < 2) {
                        continue;
                    }
                    String error = task.setClaim(pair.get(0).getAsString(), player, pair.get(1).getAsInt());
                    if (error != null) {
                        if (firstError == null) {
                            firstError = error;
                        }
                    } else {
                        applied++;
                    }
                }
            }
        } else {
            String error = task.setClaim(string(root, "item"), player, root.has("amount")
                    ? root.get("amount").getAsInt() : 0);
            if (error != null) {
                firstError = error;
            } else {
                applied = 1;
            }
        }
        if (applied > 0) {
            save();
        }
        if (firstError != null) {
            say(firstError);
        }
        push();
    }

    // ------------------------------------------------------------------
    // 清点
    // ------------------------------------------------------------------

    private static void scanSingleplayer(Minecraft minecraft) {
        MinecraftServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            return;
        }
        // 单机：真的有服务端，箱子随便读；放到服务端线程里跑，别在渲染线程碰区块
        server.execute(() -> {
            try {
                synchronized (STATE) {
                    StockpileScanner.tick(server, STATE);
                }
            } catch (Throwable t) {
                MaterialStockpile.LOGGER.warn("[备货板] 本地清点失败", t);
            }
        });
    }

    /**
     * 联机：服务端装了 Servux 的话，借 Litematica 的实体数据同步把箱子 NBT 取回来，
     * 客户端就能像服务端一样逐个容器统计；没有 Servux 就读不到箱子，这时不统计背包。
     */
    private static void scanRemote(Minecraft minecraft) {
        if (scanContainers(minecraft)) {
            return;
        }
        // 读不到箱子就什么都不统计：背包里的材料不算仓库库存
    }

    private static boolean scanContainers(Minecraft minecraft) {
        ClientLevel level = minecraft.level;
        if (level == null || !ModPresence.litematica()) {
            return false;
        }
        try {
            EntityDataManager manager = EntityDataManager.getInstance();
            if (!manager.hasServuxServer() && !manager.isBackupEnabled()) {
                // 还没探测到 Servux：先问一次，看看服务端有没有装
                requestMetadata(manager);
                return false;
            }

            String dim = level.dimension().identifier().toString();
            int tasks = 0;
            for (TaskData task : STATE.tasks.values()) {
                if (eligible(task, dim)) {
                    tasks++;
                }
            }
            if (tasks == 0) {
                return true;
            }

            StockpileScanner.BlockProbe probe = new StockpileScanner.BlockProbe() {
                @Override
                public boolean isLoaded(int x, int z) {
                    return level.hasChunk(x >> 4, z >> 4);
                }

                @Override
                public Container containerAt(int x, int y, int z) {
                    return LocalHost.containerAt(manager, level, x, y, z);
                }
            };
            int share = Math.max(32, REMOTE_SCAN_BUDGET / tasks);
            synchronized (STATE) {
                for (TaskData task : STATE.tasks.values()) {
                    if (eligible(task, dim)) {
                        StockpileScanner.scan(probe, task, share);
                    }
                }
            }
            return true;
        } catch (Throwable t) {
            warnServux(t);
            return false;
        }
    }

    private static boolean eligible(TaskData task, String dim) {
        if (task == null || task.required.isEmpty() || !task.hasBox) {
            return false;
        }
        return task.dim == null || task.dim.isBlank() || task.dim.equals(dim);
    }

    /** 单个容器：优先用实体数据（Servux / 原版 NBT 查询），拿不到再退回客户端已加载的方块实体。 */
    private static Container containerAt(EntityDataManager manager, ClientLevel level, int x, int y, int z) {
        if (!level.hasChunk(x >> 4, z >> 4)) {
            return null;
        }
        BlockPos pos = new BlockPos(x, y, z);
        // 双箱子：左右两个方块会返回同一个合并容器，只让主半边统计
        if (ContainerCounter.isSecondaryHalf(level.getBlockState(pos), pos)) {
            return null;
        }
        Container inventory = manager.getBlockInventoryWrapped(level, pos, true);
        if (inventory != null) {
            return inventory;
        }
        BlockEntity blockEntity = level.getBlockEntity(pos);
        return blockEntity instanceof Container container ? container : null;
    }

    /** 让 Litematica 去问服务端「你装 Servux 了吗」。 */
    private static void requestMetadata(EntityDataManager manager) {
        if (metadataRequested) {
            return;
        }
        metadataRequested = true;
        try {
            if (!manager.isEnabled()) {
                if (!warnedServux) {
                    warnedServux = true;
                    say("本地模式：想在服务器上统计仓库箱子，请在 Litematica 里打开「实体数据同步」"
                            + "（服务端还需要装 Servux）");
                }
                return;
            }
            manager.requestMetadata();
        } catch (Throwable t) {
            warnServux(t);
        }
    }

    private static void warnServux(Throwable t) {
        if (warnedServux) {
            return;
        }
        warnedServux = true;
        MaterialStockpile.LOGGER.warn("[备货板] 借助 Servux 读箱子失败（背包不计入仓库统计）", t);
    }


    // ------------------------------------------------------------------
    // 推送 / 持久化
    // ------------------------------------------------------------------

    /** 把当前状态塞进 BoardCache（界面和 HUD 从这里读）。 */
    public static void push() {
        long sum = versionSum();
        if (sum == lastPushed) {
            return;
        }
        try {
            synchronized (STATE) {
                BoardCache.accept(STATE.catalogue().toJson());
                TaskData selected = STATE.selectedTask(playerName());
                BoardCache.accept((selected == null ? new Board() : selected.snapshot()).toJson());
                lastPushed = sum;
            }
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 本地模式推送失败", t);
        }
    }

    private static long versionSum() {
        long sum = STATE.tasks.size();
        for (TaskData task : STATE.tasks.values()) {
            sum = sum * 31L + task.version;
        }
        return sum;
    }

    private static void load(String key) {
        STATE.reset();
        worldKey = key;
        loaded = true;
        lastPushed = -1L;
        metadataRequested = false;
        Path file = fileOf(key);
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            STATE.fromJson(Files.readString(file, StandardCharsets.UTF_8));
            MaterialStockpile.LOGGER.info("[备货板] 本地模式载入 {} 份任务（{}）", STATE.tasks.size(), key);
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 读取本地任务失败：{}", file, t);
        }
    }

    private static void save() {
        Path file = fileOf(worldKey);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, STATE.toJson(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 写入本地任务失败：{}", file, t);
        }
    }

    static Path fileOf(String key) {
        return FabricLoader.getInstance().getConfigDir()
                .resolve(DIR_NAME)
                .resolve(WorldKey.sanitize(key) + ".json");
    }

    private static String playerName() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.player == null ? "" : minecraft.player.getName().getString();
    }

    private static String string(JsonObject root, String key) {
        if (root.has(key) && !root.get(key).isJsonNull()) {
            try {
                return root.get(key).getAsString();
            } catch (Throwable ignored) {
                return "";
            }
        }
        return "";
    }

    private static void say(String text) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            minecraft.player.sendSystemMessage(Component.literal("§e[备货板] §r" + text));
        }
    }
}