package cn.materialstockpile.server;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.TaskList;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * 文件里还有 {@code version} 字段，老版本（只有一份任务）的存档会被自动迁移过来。
 */
public final class StockpileState {
    /** 存档格式版本：1 = 老的单任务格式，2 = 多任务。 */
    private static final int FILE_VERSION = 2;

    public final LinkedHashMap<String, TaskData> tasks = new LinkedHashMap<>();
    /** 玩家名 -> 选中的任务 id。 */
    public final Map<String, String> playerSelection = new HashMap<>();

    private transient boolean loaded;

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
        if (id == null || this.tasks.remove(id) == null) {
            return false;
        }
        this.playerSelection.values().removeIf(id::equals);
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
            this.playerSelection.remove(playerName);
        } else {
            this.playerSelection.put(playerName, taskId);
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
                    players.size(), task.hasBox, task.multiplier(), fillNeed, fillMissing));
        }
        return list;
    }

    public void reset() {
        this.tasks.clear();
        this.playerSelection.clear();
        this.loaded = false;
    }

    // ------------------------------------------------------------------
    // 持久化
    // ------------------------------------------------------------------

    public void load(MinecraftServer server) {
        this.loaded = true;
        Path file = fileOf(server);
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            this.fromJson(json);
            MaterialStockpile.LOGGER.info("[备货板] 已载入 {} 份备货任务", this.tasks.size());
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 读取 {} 失败，按空任务处理", file, t);
        }
    }

    public void save(MinecraftServer server) {
        Path file = fileOf(server);
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, this.toJson(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            MaterialStockpile.LOGGER.warn("[备货板] 写入 {} 失败", file, e);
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
        JsonObject root = new JsonObject();
        root.addProperty("version", FILE_VERSION);

        JsonArray tasksArray = new JsonArray();
        for (TaskData task : this.tasks.values()) {
            tasksArray.add(task.toJson());
        }
        root.add("tasks", tasksArray);

        JsonObject players = new JsonObject();
        for (Map.Entry<String, String> entry : this.playerSelection.entrySet()) {
            players.addProperty(entry.getKey(), entry.getValue());
        }
        root.add("players", players);
        return root.toString();
    }

    public void fromJson(String json) {
        JsonElement parsed = JsonParser.parseString(json);
        if (!parsed.isJsonObject()) {
            return;
        }
        JsonObject root = parsed.getAsJsonObject();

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
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("players").entrySet()) {
                String taskId = entry.getValue().getAsString();
                if (this.tasks.containsKey(taskId)) {
                    this.playerSelection.put(entry.getKey(), taskId);
                }
            }
        }
    }

    private static String normalizeId(String id) {
        if (id == null || id.isBlank()) {
            return UUID.randomUUID().toString();
        }
        String trimmed = id.trim();
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }
}
