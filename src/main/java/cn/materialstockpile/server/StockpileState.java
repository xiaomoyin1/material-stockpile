package cn.materialstockpile.server;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.TaskList;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * 服务端全部权威数据：多份备货任务 + 每个玩家当前选中哪一份。
 *
 * <p>存在存档目录下的 {@code material_stockpile.json}，跟着世界一起走。
 * 短时间内多次切换任务只写旁边的 {@code material_stockpile.selections.json}。
 * 它通过存档批次号关联主文件，不能覆盖已更新或已删除的任务。旧存档继续读取 players。
 */
public final class StockpileState {
    /** 存档格式版本：1 = 老的单任务格式，2 = 多任务。 */
    private static final int FILE_VERSION = 2;

    public final LinkedHashMap<String, TaskData> tasks = new LinkedHashMap<>();
    /** 玩家名 -> 选中的任务 id。 */
    public final Map<String, String> playerSelection = new HashMap<>();

    private transient boolean loaded;
    private transient boolean selectionDirty, savePending, backupOriginal;
    private transient String generation = "";

    public boolean isLoaded() {
        return this.loaded;
    }

    public TaskData task(String id) {
        return id == null ? null : this.tasks.get(id);
    }

    /** 拿到任务，没有就新建一个（同一份投影重复提交会更新原任务）。 */
    public TaskData ensureTask(String id) {
        String taskId = normalizeId(id);
        TaskData existing = this.tasks.get(taskId);
        if (existing != null) {
            return existing;
        }
        TaskData created = new TaskData();
        addTask(taskId, created);
        return created;
    }

    void addTask(String id, TaskData task) {
        task.id = normalizeId(id);
        this.tasks.put(task.id, task);
    }

    public boolean removeTask(String id) {
        TaskData task = task(id);
        if (task == null || task.hasLockedRegion() || this.tasks.remove(id) == null) {
            return false;
        }
        if (this.playerSelection.values().removeIf(id::equals)) selectionDirty = true;
        return true;
    }

    public TaskData firstTask() {
        return this.tasks.isEmpty() ? null : this.tasks.values().iterator().next();
    }

    /** 该玩家选中的任务；没选过 / 选的任务被删了就给第一个。 */
    public TaskData selectedTask(String playerName) {
        if (playerName != null) {
            TaskData task = this.tasks.get(this.playerSelection.getOrDefault(playerName, ""));
            if (task != null) {
                return task;
            }
        }
        return this.firstTask();
    }

    public void select(String playerName, String taskId) {
        if (playerName == null) {
            return;
        }
        if (taskId == null || !this.tasks.containsKey(taskId)) {
            if (this.playerSelection.remove(playerName) != null) selectionDirty = true;
        } else {
            if (!taskId.equals(this.playerSelection.put(playerName, taskId))) selectionDirty = true;
        }
    }

    /** 给客户端的任务目录（只有概要，体积小）。 */
    public TaskList catalogue() {
        TaskList list = new TaskList();
        for (TaskData task : this.tasks.values()) {
            Set<String> players = new HashSet<>();
            for (Map<String, Integer> byPlayer : task.claims.values()) {
                players.addAll(byPlayer.keySet());
            }
            for (Map<String, Integer> byPlayer : task.fillClaims.values()) {
                players.addAll(byPlayer.keySet());
            }
            long fillNeed = task.requiredTotal(TaskData.LIST_FILL);
            long fillMissing = task.missingTotal(TaskData.LIST_FILL);
            list.tasks.add(new TaskList.Summary(
                    task.id, task.name, task.fileName, task.editor, task.totalRequiredKinds(),
                    task.requiredTotal() + fillNeed,
                    task.missingTotal() + fillMissing,
                    players.size(), task.hasBox || task.hasRegion(true), task.multiplier(), fillNeed, fillMissing));
        }
        return list;
    }

    public void reset() {
        this.tasks.clear();
        this.playerSelection.clear();
        this.loaded = false;
        this.generation = "";
        this.selectionDirty = this.savePending = this.backupOriginal = false;
    }

    // ------------------------------------------------------------------
    // 持久化
    // ------------------------------------------------------------------

    public void load(MinecraftServer server) {
        loadFile(fileOf(server));
    }

    void loadFile(Path file) {
        this.loaded = true;
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            this.fromJson(json);
            MaterialStockpile.LOGGER.info("[备货板] 已载入 {} 份备货任务", this.tasks.size());
        } catch (IOException | RuntimeException t) {
            tasks.clear();
            playerSelection.clear();
            backupOriginal = true;
            MaterialStockpile.LOGGER.warn("[备货板] 读取 {} 失败，原文件将在下次写入前备份", file, t);
            return;
        }
        Path selections = selectionFile(file);
        if (generation.isEmpty() || !Files.isRegularFile(selections)) return;
        try {
            JsonObject saved = JsonParser.parseString(Files.readString(selections)).getAsJsonObject();
            if (generation.equals(saved.get("generation").getAsString())) readPlayers(saved.getAsJsonObject("players"));
        } catch (IOException | RuntimeException t) {
            MaterialStockpile.LOGGER.warn("[备货板] 读取 {} 失败，使用主存档中的任务选择", selections, t);
        }
    }

    public void save(MinecraftServer server) {
        saveFile(fileOf(server));
    }

    void saveFile(Path file) {
        if (file == null) return;
        savePending = true;
        try {
            if (backupOriginal && Files.isRegularFile(file)) {
                Files.copy(file, file.resolveSibling(file.getFileName() + ".bak-" + UUID.randomUUID()));
                backupOriginal = false;
            }
            String next = UUID.randomUUID().toString();
            atomicWrite(file, toJson(next));
            generation = next;
            for (TaskData task : tasks.values()) task.contributionsDirty = false;
            savePending = selectionDirty = false;
        } catch (IOException e) {
            MaterialStockpile.LOGGER.warn("[备货板] 写入 {} 失败", file, e);
        }
    }

    void flushSelections(MinecraftServer server) {
        if (savePending || selectionDirty) flushFile(fileOf(server));
    }

    void flushFile(Path file) {
        if (file == null || (!savePending && !selectionDirty)) return;
        if (savePending || generation.isEmpty()) {
            // 老存档第一次写入需要生成批次号。
            saveFile(file);
            return;
        }
        JsonObject latest = new JsonObject();
        latest.addProperty("generation", generation);
        latest.add("players", playersJson());
        try {
            atomicWrite(selectionFile(file), latest.toString());
            selectionDirty = false;
        } catch (IOException e) {
            MaterialStockpile.LOGGER.warn("[备货板] 写入玩家选择失败，稍后重试", e);
        }
    }

    private static Path selectionFile(Path file) {
        return file.resolveSibling("material_stockpile.selections.json");
    }

    private static void atomicWrite(Path file, String json) throws IOException {
        Path directory = Files.createDirectories(file.toAbsolutePath().getParent());
        Path temp = Files.createTempFile(directory, "material_stockpile-", ".tmp");
        try {
            try (FileChannel out = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = StandardCharsets.UTF_8.encode(json);
                while (buffer.hasRemaining()) out.write(buffer);
                out.force(true);
            }
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static Path fileOf(MinecraftServer server) {
        if (server == null) {
            return null;
        }
        try {
            return server.getWorldPath(LevelResource.ROOT).resolve("material_stockpile.json");
        } catch (Throwable t) {
            return null;
        }
    }

    public String toJson() {
        return toJson(generation);
    }

    private String toJson(String batch) {
        JsonObject root = new JsonObject();
        if (!batch.isEmpty()) root.addProperty("generation", batch);
        root.addProperty("version", FILE_VERSION);

        JsonArray tasksArray = new JsonArray();
        for (TaskData task : this.tasks.values()) {
            tasksArray.add(task.toJson());
        }
        root.add("tasks", tasksArray);

        root.add("players", playersJson());
        return root.toString();
    }

    private JsonObject playersJson() {
        JsonObject players = new JsonObject();
        for (Map.Entry<String, String> entry : this.playerSelection.entrySet()) {
            players.addProperty(entry.getKey(), entry.getValue());
        }
        return players;
    }

    public void fromJson(String json) {
        JsonElement parsed = JsonParser.parseString(json);
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("无效的备货存档");
        }
        JsonObject root = parsed.getAsJsonObject();
        if ((!root.has("tasks") || !root.get("tasks").isJsonArray()) && !root.has("required")) {
            throw new IllegalArgumentException("存档缺少备货任务");
        }
        generation = root.has("generation") ? root.get("generation").getAsString() : "";
        savePending = selectionDirty = false;

        this.tasks.clear();
        this.playerSelection.clear();

        if (root.has("tasks") && root.get("tasks").isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray("tasks")) {
                if (!element.isJsonObject()) {
                    continue;
                }
                TaskData task = TaskData.fromJson(element.getAsJsonObject());
                if (task.id.isBlank()) {
                    task.id = UUID.randomUUID().toString();
                }
                this.tasks.put(task.id, task);
            }
        } else if (root.has("required")) {
            // 老格式（1.x）：整个存档只有一份任务，迁移成一份带随机 id 的任务
            TaskData migrated = TaskData.fromJson(root);
            migrated.id = UUID.randomUUID().toString();
            this.tasks.put(migrated.id, migrated);
            MaterialStockpile.LOGGER.info("[备货板] 已把老格式的单任务存档迁移成多任务格式");
        }

        if (root.has("players") && root.get("players").isJsonObject()) {
            readPlayers(root.getAsJsonObject("players"));
        }
    }

    private void readPlayers(JsonObject players) {
        Map<String, String> selected = new HashMap<>();
        for (var entry : players.entrySet()) {
            String id = entry.getValue().getAsString();
            if (tasks.containsKey(id)) selected.put(entry.getKey(), id);
        }
        playerSelection.clear();
        playerSelection.putAll(selected);
    }

    private static String normalizeId(String id) {
        if (id == null || id.isBlank()) {
            return UUID.randomUUID().toString();
        }
        String trimmed = id.trim();
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }
}
