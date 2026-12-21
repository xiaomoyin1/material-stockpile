package cn.materialstockpile.server;

import cn.materialstockpile.net.Board;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一份「备货任务」：对应一个投影，有自己的材料清单、仓库区域、清点结果和认领。
 *
 * <p>多个任务可以同时存在（和共享原理图一样，一份投影一个任务），
 * 玩家各自选一份来跟进和认领。
 */
public final class TaskData {
    /** 一条任务最多多少种材料。512 × 约 60 字符 ≈ 30 KB，接近报文上限。 */
    public static final int MAX_ITEMS = 512;
    /** 单项需求上限。 */
    public static final int MAX_NEED = 100_000_000;
    /** 认领上限也受需求约束，这里只是兜底。 */
    public static final int MAX_CLAIM = 100_000_000;

    /** 任务 id：用投影放置的 hashId（UUID 字符串），同一份投影永远映射到同一个任务。 */
    public String id = "";
    public String name = "";
    /** 来源投影文件名（{@code 主塔.litematic}）。老存档没有这个字段，读出来就是空。 */
    public String fileName = "";
    public final LinkedHashMap<String, Integer> required = new LinkedHashMap<>();
    /** 容器填充物那一套需求：和建筑材料分开认领、分开算缺口。 */
    public final LinkedHashMap<String, Integer> fillRequired = new LinkedHashMap<>();
    // 两张表都保存换算后的目标量。换倍数前先整除原倍数，库存和认领保持实数。
    private int multiplier = 1;
    private boolean manualMultiplier;
    public boolean hasBox;
    public String dim = "";
    public int[] box = {0, 0, 0, 0, 0, 0};
    public String editor = "";
    public long version;
    /** 物品 id -> 玩家名 -> 认领数量。会跟着存档保存。 */
    /** 被忽略的材料 id：不计入需求，也不显示在 HUD 上。 */
    public final java.util.LinkedHashSet<String> ignored = new java.util.LinkedHashSet<>();
    public final LinkedHashMap<String, LinkedHashMap<String, Integer>> claims = new LinkedHashMap<>();
    /** 填充物自己的忽略列表和认领表。 */
    public final java.util.LinkedHashSet<String> fillIgnored = new java.util.LinkedHashSet<>();
    /** 填充物的样本 NBT（SNBT 字符串）：装了东西的潜影盒长什么样，界面按它画图标。 */
    public final java.util.LinkedHashMap<String, String> fillSamples = new java.util.LinkedHashMap<>();
    public final LinkedHashMap<String, LinkedHashMap<String, Integer>> fillClaims = new LinkedHashMap<>();

    // ---- 运行期 ----
    public final transient Map<String, Integer> stored = new HashMap<>();
    public final transient TaskScan scan = new TaskScan();
    public transient long lastScanMillis;
    public transient boolean dirty;

    /** 两套收集模式：建筑材料 / 容器填充物。 */
    public static final String LIST_BLOCK = "block";
    public static final String LIST_FILL = "fill";

    public int multiplier() { return this.multiplier; }

    /** 从投影导入时，玩家在备货板手动设置的倍数优先。 */
    public int importMultiplier(int suggested) {
        return this.manualMultiplier ? this.multiplier : suggested;
    }

    /**
     * 新建或重新导入任务。两个输入都是单份数量，所有校验在改动现有任务之前完成。
     * 缩小目标时保留已分工的数据，若额度不够则提示先撤销超出的认领。
     */
    public String importNeeds(Map<String, Integer> blocks, Map<String, Integer> fill, int suggested) {
        int factor = importMultiplier(suggested);
        String error = validateTargets(blocks, fill, 1, factor);
        if (error != null) return error;
        this.required.clear();
        this.fillRequired.clear();
        blocks.forEach((key, n) -> this.required.put(key, n * factor));
        fill.forEach((key, n) -> this.fillRequired.put(key, n * factor));
        this.multiplier = factor;
        this.claims.keySet().retainAll(this.required.keySet());
        this.fillClaims.keySet().retainAll(this.fillRequired.keySet());
        this.ignored.retainAll(this.required.keySet());
        this.fillIgnored.retainAll(this.fillRequired.keySet());
        invalidateScan();
        this.version++;
        return null;
    }

    /** 只改目标量。已清点的数量、仓库位置和正在进行的扫描都不需要重置。 */
    public String setMultiplier(int factor) {
        String error = validateTargets(this.required, this.fillRequired, this.multiplier, factor);
        if (error != null) return error;
        int previous = this.multiplier;
        this.required.replaceAll((key, n) -> n / previous * factor);
        this.fillRequired.replaceAll((key, n) -> n / previous * factor);
        this.multiplier = factor;
        this.manualMultiplier = true;
        this.version++;
        return null;
    }

    private String validateTargets(Map<String, Integer> blocks, Map<String, Integer> fill,
                                   int previous, int factor) {
        if (factor < 1 || factor > MAX_NEED) return "备货倍数必须是 1 到 " + MAX_NEED + " 的整数。";
        if (blocks.isEmpty()) return "任务里没有建筑材料。";
        if (blocks.size() > MAX_ITEMS || fill.size() > MAX_ITEMS) return "每张材料表最多支持 " + MAX_ITEMS + " 种物品。";
        for (String list : List.of(LIST_BLOCK, LIST_FILL)) {
            Map<String, Integer> entries = isFillList(list) ? fill : blocks;
            for (var entry : entries.entrySet()) {
                int n = entry.getValue();
                if (n <= 0 || n % previous != 0) return "材料数量无效，请重新导入投影。";
                long target = (long) (n / previous) * factor;
                if (target > MAX_NEED) {
                    return entry.getKey() + " 超过单项上限，最多可设 " + MAX_NEED / (n / previous) + " 倍。";
                }
                if (claimedTotal(list, entry.getKey()) > target) {
                    return entry.getKey() + " 已认领量超过新目标，请先取消多余认领。";
                }
            }
        }
        return null;
    }

    public static boolean isFillList(String list) {
        return LIST_FILL.equals(list);
    }

    private LinkedHashMap<String, Integer> requiredOf(String list) {
        return isFillList(list) ? this.fillRequired : this.required;
    }

    private LinkedHashMap<String, LinkedHashMap<String, Integer>> claimsOf(String list) {
        return isFillList(list) ? this.fillClaims : this.claims;
    }

    private java.util.Set<String> ignoredOf(String list) {
        return isFillList(list) ? this.fillIgnored : this.ignored;
    }

    public int requiredCount(String list) {
        java.util.Set<String> skip = ignoredOf(list);
        int count = 0;
        for (String itemId : requiredOf(list).keySet()) {
            if (!skip.contains(itemId)) {
                count++;
            }
        }
        return count;
    }

    public long requiredTotal(String list) {
        java.util.Set<String> skip = ignoredOf(list);
        long sum = 0;
        for (Map.Entry<String, Integer> entry : requiredOf(list).entrySet()) {
            if (!skip.contains(entry.getKey())) {
                sum += entry.getValue();
            }
        }
        return sum;
    }

    /** 同一个物品同时列在两页时，先满足建筑，余量给填充物。 */
    private int allocated(String list, String id) {
        int count = Math.max(0, this.stored.getOrDefault(id, 0));
        if (!this.fillRequired.containsKey(id) || !this.required.containsKey(id)) return count;
        int block = this.ignored.contains(id) ? 0
                : this.fillIgnored.contains(id) ? count : Math.min(count, this.required.get(id));
        return isFillList(list) ? count - block : block;
    }

    public long missingTotal(String list) {
        java.util.Set<String> skip = ignoredOf(list);
        long sum = 0;
        for (Map.Entry<String, Integer> entry : requiredOf(list).entrySet()) {
            if (skip.contains(entry.getKey())) {
                continue;
            }
            sum += Math.max(0, entry.getValue() - allocated(list, entry.getKey()));
        }
        return sum;
    }

    public long storedTotal(String list) {
        long sum = 0;
        for (String id : requiredOf(list).keySet()) {
            if (!ignoredOf(list).contains(id)) sum += allocated(list, id);
        }
        return sum;
    }

    public double progress(String list) {
        long need = requiredTotal(list);
        if (need <= 0) {
            return 1.0;
        }
        return Math.max(0.0, Math.min(1.0, (double) (need - missingTotal(list)) / (double) need));
    }

    public int requiredCount() {
        return requiredCount(LIST_BLOCK);
    }

    public long requiredTotal() {
        return requiredTotal(LIST_BLOCK);
    }

    public long missingTotal() {
        return missingTotal(LIST_BLOCK);
    }

    public long storedTotal() {
        return storedTotal(LIST_BLOCK);
    }

    public double progress() {
        return progress(LIST_BLOCK);
    }

    /** 某个物品总共被认领了多少（指定那一套列表）。 */
    public int claimedTotal(String list, String itemId) {
        LinkedHashMap<String, Integer> byPlayer = claimsOf(list).get(itemId);
        if (byPlayer == null) {
            return 0;
        }
        int sum = 0;
        for (int value : byPlayer.values()) {
            sum += value;
        }
        return sum;
    }

    public int claimedBy(String list, String itemId, String playerName) {
        LinkedHashMap<String, Integer> byPlayer = claimsOf(list).get(itemId);
        if (byPlayer == null || playerName == null) {
            return 0;
        }
        return byPlayer.getOrDefault(playerName, 0);
    }

    /** 某个物品总共被认领了多少（建筑材料）。 */
    public int claimedTotal(String itemId) {
        return claimedTotal(LIST_BLOCK, itemId);
    }

    public int claimedBy(String itemId, String playerName) {
        return claimedBy(LIST_BLOCK, itemId, playerName);
    }

    /**
     * 设置某人对某材料的认领数量（绝对值，0 = 撤销）。
     *
     * @return 出错信息；成功返回 null
     */
    public String setClaim(String itemId, String playerName, int amount) {
        return setClaim(LIST_BLOCK, itemId, playerName, amount);
    }

    /**
     * 同上，但指定哪一套列表（建筑材料 / 容器填充物）。两套认领完全独立。
     */
    public String setClaim(String list, String itemId, String playerName, int amount) {
        Integer need = requiredOf(list).get(itemId);
        if (need == null) {
            return "任务里没有这种材料";
        }
        if (playerName == null || playerName.isBlank()) {
            return "拿不到玩家名";
        }
        int wanted = Math.max(0, Math.min(amount, MAX_CLAIM));
        int mine = this.claimedBy(list, itemId, playerName);
        int others = this.claimedTotal(list, itemId) - mine;
        int missing = Math.max(0, need - allocated(list, itemId));
        // 旧的分工允许随时撤销。多人同时提交时，以最新一轮的仓库缺口为准。
        if (wanted > mine && (long) others + wanted > missing) {
            return String.format("当前还缺 %d，别人已认领 %d，你还能增加 %d",
                    missing, others, Math.max(0, missing - others - mine));
        }

        LinkedHashMap<String, LinkedHashMap<String, Integer>> claimMap = claimsOf(list);
        if (wanted == 0) {
            LinkedHashMap<String, Integer> byPlayer = claimMap.get(itemId);
            if (byPlayer != null) {
                byPlayer.remove(playerName);
                if (byPlayer.isEmpty()) {
                    claimMap.remove(itemId);
                }
            }
        } else {
            claimMap.computeIfAbsent(itemId, key -> new LinkedHashMap<>()).put(playerName, wanted);
        }
        this.version++;
        return null;
    }

    /**
     * 忽略 / 取消忽略某种材料。忽略的不计入需求，也不进 HUD。
     *
     * @return 有没有变化
     */
    public boolean setIgnored(String itemId, boolean ignore) {
        return setIgnored(LIST_BLOCK, itemId, ignore);
    }

    /** 同上，但指定哪一套列表。 */
    public boolean setIgnored(String list, String itemId, boolean ignore) {
        if (itemId == null || itemId.isBlank() || !requiredOf(list).containsKey(itemId)) {
            return false;
        }
        java.util.Set<String> skip = ignoredOf(list);
        boolean changed = ignore ? skip.add(itemId) : skip.remove(itemId);
        if (changed) {
            this.version++;
        }
        return changed;
    }

    /** 扫出来的数字变了就抬版本号，顺便标记要给客户端重推。 */
    public void replaceStored(Map<String, Integer> newStored) {
        if (newStored.equals(this.stored)) {
            return;
        }
        this.stored.clear();
        this.stored.putAll(newStored);
        this.version++;
        this.dirty = true;
    }

    /** 生成给客户端的详情。 */
    public Board snapshot() {
        Board board = new Board();
        board.id = this.id;
        board.multiplier = this.multiplier;
        board.name = this.name;
        board.fileName = this.fileName;
        board.hasBox = this.hasBox;
        board.ignored.addAll(this.ignored);
        board.fillIgnored.addAll(this.fillIgnored);
        board.fillSamples.putAll(this.fillSamples);
        board.boxLoaded = !this.scan.waitingForChunk;
        board.dim = this.dim;
        board.box = this.box.clone();
        board.editor = this.editor;
        board.scanPercent = StockpileScanner.percent(this);
        for (Map.Entry<String, Integer> entry : this.required.entrySet()) {
            String itemId = entry.getKey();
            List<Board.Claim> claims = new ArrayList<>();
            LinkedHashMap<String, Integer> byPlayer = this.claims.get(itemId);
            if (byPlayer != null) {
                for (Map.Entry<String, Integer> claim : byPlayer.entrySet()) {
                    claims.add(new Board.Claim(claim.getKey(), claim.getValue()));
                }
            }
            board.rows.add(new Board.Row(itemId, entry.getValue(), allocated(LIST_BLOCK, itemId), claims));
        }
        for (Map.Entry<String, Integer> entry : this.fillRequired.entrySet()) {
            String itemId = entry.getKey();
            List<Board.Claim> claims = new ArrayList<>();
            LinkedHashMap<String, Integer> byPlayer = this.fillClaims.get(itemId);
            if (byPlayer != null) {
                for (Map.Entry<String, Integer> claim : byPlayer.entrySet()) {
                    claims.add(new Board.Claim(claim.getKey(), claim.getValue()));
                }
            }
            board.fillRows.add(new Board.Row(itemId, entry.getValue(), allocated(LIST_FILL, itemId), claims));
        }
        return board;
    }

    public void setBox(int[] raw) {
        if (raw == null || raw.length < 6) {
            return;
        }
        int[] normalized = new int[6];
        for (int axis = 0; axis < 3; axis++) {
            int a = raw[axis];
            int b = raw[axis + 3];
            normalized[axis] = Math.min(a, b);
            normalized[axis + 3] = Math.max(a, b);
        }
        this.box = normalized;
    }

    /**
     * 设置仓库区域并校验（服务端和客户端本地模式共用一份，别再各写一套）。
     *
     * @return 成功返回 true；框选为 0 格或超过上限时返回 false（此时 hasBox 保持原样）
     */
    public boolean applyRegion(String dim, int[] raw, long maxVolume) {
        if (raw == null || raw.length < 6) {
            return false;
        }
        long volume = volumeOf(raw);
        if (volume <= 0 || volume > maxVolume) {
            return false;
        }
        setBox(raw);
        this.dim = dim == null ? "" : dim;
        this.hasBox = true;
        this.version++;
        invalidateScan();
        return true;
    }

    public long boxVolume() {
        return volumeOf(this.box);
    }

    static long volumeOf(int[] raw) {
        long size = 1;
        for (int i = 0; i < 3; i++) {
            long length = Math.abs((long) raw[i + 3] - raw[i]) + 1;
            if (size > Long.MAX_VALUE / length) return Long.MAX_VALUE;
            size *= length;
        }
        return size;
    }

    /** 任务内容变了：清点结果和进度作废。 */
    public void invalidateScan() {
        this.stored.clear();
        this.lastScanMillis = 0L;
        this.scan.reset();
    }

    // ------------------------------------------------------------------
    // JSON
    // ------------------------------------------------------------------

    public JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("id", this.id);
        root.addProperty("multiplier", this.multiplier);
        root.addProperty("manualMultiplier", this.manualMultiplier);
        root.addProperty("name", this.name);
        root.addProperty("file", this.fileName == null ? "" : this.fileName);
        root.addProperty("editor", this.editor);
        if (!this.ignored.isEmpty()) {
            JsonArray ignoreArray = new JsonArray();
            for (String itemId : this.ignored) {
                ignoreArray.add(itemId);
            }
            root.add("ignore", ignoreArray);
        }
        root.addProperty("hasBox", this.hasBox);
        root.addProperty("dim", this.dim);
        root.addProperty("version", this.version);

        JsonArray boxArray = new JsonArray();
        for (int value : this.box) {
            boxArray.add(value);
        }
        root.add("box", boxArray);

        JsonObject items = new JsonObject();
        for (Map.Entry<String, Integer> entry : this.required.entrySet()) {
            items.addProperty(entry.getKey(), entry.getValue());
        }
        root.add("required", items);

        JsonObject claimsJson = new JsonObject();
        for (Map.Entry<String, LinkedHashMap<String, Integer>> entry : this.claims.entrySet()) {
            JsonObject byPlayer = new JsonObject();
            for (Map.Entry<String, Integer> claim : entry.getValue().entrySet()) {
                byPlayer.addProperty(claim.getKey(), claim.getValue());
            }
            claimsJson.add(entry.getKey(), byPlayer);
        }
        root.add("claims", claimsJson);

        if (!this.fillRequired.isEmpty()) {
            JsonObject fillItems = new JsonObject();
            for (Map.Entry<String, Integer> entry : this.fillRequired.entrySet()) {
                fillItems.addProperty(entry.getKey(), entry.getValue());
            }
            root.add("fillRequired", fillItems);
        }
        if (!this.fillIgnored.isEmpty()) {
            JsonArray fillIgnoreArray = new JsonArray();
            for (String itemId : this.fillIgnored) {
                fillIgnoreArray.add(itemId);
            }
            root.add("fillIgnore", fillIgnoreArray);
        }
        if (!this.fillClaims.isEmpty()) {
            JsonObject fillClaimsJson = new JsonObject();
            for (Map.Entry<String, LinkedHashMap<String, Integer>> entry : this.fillClaims.entrySet()) {
                JsonObject byPlayer = new JsonObject();
                for (Map.Entry<String, Integer> claim : entry.getValue().entrySet()) {
                    byPlayer.addProperty(claim.getKey(), claim.getValue());
                }
                fillClaimsJson.add(entry.getKey(), byPlayer);
            }
            root.add("fillClaims", fillClaimsJson);
        }
        if (!this.fillSamples.isEmpty()) {
            JsonObject samplesJson = new JsonObject();
            for (Map.Entry<String, String> entry : this.fillSamples.entrySet()) {
                samplesJson.addProperty(entry.getKey(), entry.getValue());
            }
            root.add("fillSamples", samplesJson);
        }
        return root;
    }

    public static TaskData fromJson(JsonObject root) {
        TaskData task = new TaskData();
        task.id = stringOr(root, "id", "");
        task.name = stringOr(root, "name", "");
        task.fileName = stringOr(root, "file", "");
        task.editor = stringOr(root, "editor", "");
        task.hasBox = root.has("hasBox") && root.get("hasBox").getAsBoolean();
        if (root.has("ignore") && root.get("ignore").isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray("ignore")) {
                if (!element.isJsonNull()) {
                    task.ignored.add(element.getAsString());
                }
            }
        }
        task.dim = stringOr(root, "dim", "");
        task.version = root.has("version") ? root.get("version").getAsLong() : 0L;

        if (root.has("box") && root.get("box").isJsonArray()) {
            JsonArray boxArray = root.getAsJsonArray("box");
            int[] box = new int[6];
            for (int i = 0; i < 6 && i < boxArray.size(); i++) {
                box[i] = boxArray.get(i).getAsInt();
            }
            task.setBox(box);
            if (!task.hasBox && boxArray.size() == 6 && !task.dim.isBlank()
                    && java.util.Arrays.stream(box).anyMatch(v -> v != 0)) {
                task.hasBox = true;
            }
        }

        if (root.has("required") && root.get("required").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("required").entrySet()) {
                int need = entry.getValue().getAsInt();
                if (need > 0 && task.required.size() < MAX_ITEMS) {
                    task.required.put(entry.getKey(), Math.min(need, MAX_NEED));
                }
            }
        }

        if (root.has("claims") && root.get("claims").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("claims").entrySet()) {
                if (!entry.getValue().isJsonObject() || !task.required.containsKey(entry.getKey())) {
                    continue;
                }
                LinkedHashMap<String, Integer> byPlayer = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> claim : entry.getValue().getAsJsonObject().entrySet()) {
                    int amount = claim.getValue().getAsInt();
                    if (amount > 0) {
                        byPlayer.put(claim.getKey(), Math.min(amount, MAX_CLAIM));
                    }
                }
                if (!byPlayer.isEmpty()) {
                    task.claims.put(entry.getKey(), byPlayer);
                }
            }
        }

        if (root.has("fillRequired") && root.get("fillRequired").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("fillRequired").entrySet()) {
                int need = entry.getValue().getAsInt();
                if (need > 0 && task.fillRequired.size() < MAX_ITEMS) {
                    task.fillRequired.put(entry.getKey(), Math.min(need, MAX_NEED));
                }
            }
        }
        if (root.has("fillIgnore") && root.get("fillIgnore").isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray("fillIgnore")) {
                if (!element.isJsonNull()) {
                    task.fillIgnored.add(element.getAsString());
                }
            }
        }
        if (root.has("fillClaims") && root.get("fillClaims").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("fillClaims").entrySet()) {
                if (!entry.getValue().isJsonObject() || !task.fillRequired.containsKey(entry.getKey())) {
                    continue;
                }
                LinkedHashMap<String, Integer> byPlayer = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> claim : entry.getValue().getAsJsonObject().entrySet()) {
                    int amount = claim.getValue().getAsInt();
                    if (amount > 0) {
                        byPlayer.put(claim.getKey(), Math.min(amount, MAX_CLAIM));
                    }
                }
                if (!byPlayer.isEmpty()) {
                    task.fillClaims.put(entry.getKey(), byPlayer);
                }
            }
        }

        if (root.has("fillSamples") && root.get("fillSamples").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("fillSamples").entrySet()) {
                if (!task.fillRequired.containsKey(entry.getKey())) {
                    continue;
                }
                try {
                    String snbt = entry.getValue().getAsString();
                    if (snbt.length() <= 16000) {
                        task.fillSamples.put(entry.getKey(), snbt);
                    }
                } catch (Throwable ignored) {
                    // 坏样本丢掉就行
                }
            }
        }

        // 2.42 只保存总量，无法推断当时的投影倍率，因此将旧清单视为一份。
        int saved = cn.materialstockpile.net.ClientOps.parseMultiplier(stringOr(root, "multiplier", "1"));
        if (saved > 0 && task.required.values().stream().allMatch(n -> n % saved == 0)
                && task.fillRequired.values().stream().allMatch(n -> n % saved == 0)) {
            task.multiplier = saved;
            task.manualMultiplier = Boolean.parseBoolean(stringOr(root, "manualMultiplier", "false"));
        }
        return task;
    }

    /** 从一段 JSON 字符串解析（离线校验和将来可能的导入用）。 */
    public static TaskData fromJson(String json) {
        if (json == null || json.isBlank()) {
            return new TaskData();
        }
        try {
            com.google.gson.JsonElement parsed = com.google.gson.JsonParser.parseString(json);
            return parsed.isJsonObject() ? fromJson(parsed.getAsJsonObject()) : new TaskData();
        } catch (Throwable t) {
            return new TaskData();
        }
    }

    private static String stringOr(JsonObject root, String key, String fallback) {
        try {
            return root.has(key) ? root.get(key).getAsString() : fallback;
        } catch (Throwable t) {
            return fallback;
        }
    }

    /** 每个任务独立的扫描进度（多任务时可以各扫各的）。 */
    public static final class TaskScan {
        public int cursor;
        public long volume;
        public int minX;
        public int minY;
        public int minZ;
        public int sizeX;
        public int sizeZ;
        public String signature = "";
        public int cooldown;
        /** 扫到没加载的区块，先停在原地等它加载，别把已有结果当成 0。 */
        public boolean waitingForChunk;
        public final java.util.Set<String> filter = new java.util.HashSet<>();
        public final Map<String, Integer> accumulator = new HashMap<>();

        public void reset() {
            this.cursor = 0;
            this.volume = 0;
            this.signature = "";
            this.cooldown = 0;
            this.waitingForChunk = false;
            this.filter.clear();
            this.accumulator.clear();
        }
    }
}
