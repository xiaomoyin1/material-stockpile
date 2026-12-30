package cn.materialstockpile.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 一份任务的详情快照：某项要多少、仓库里有多少、谁认领了多少。
 *
 * <p>服务端只把「玩家当前选中的那份任务」的详情发给他，避免多任务时报文爆掉。
 */
public final class Board {
    /** 任务 id（投影放置的 hashId）。 */
    public String id = "";
    public int multiplier = 1;
    /** 任务名，一般就是投影名字。 */
    public String name = "";
    /** 来源投影文件名（例如 {@code 主塔.litematic}），没有就空着。 */
    public String fileName = "";
    /** 是否已经框选了仓库区域。 */
    public boolean hasBox;
    /** 仓库那片区块现在加载着没有（没加载时数字是上一轮的，别清零）。 */
    public boolean boxLoaded = true;
    /** 仓库所在维度，形如 minecraft:overworld。 */
    public String dim = "";
    /** 仓库包围盒：x1,y1,z1,x2,y2,z2（已归一化）。 */
    public int[] box = {0, 0, 0, 0, 0, 0};
    /** 最后一次提交任务 / 区域的玩家名。 */
    public String editor = "";
    /** 本轮区域清点进度，100 表示上一轮已经扫完。 */
    public int scanPercent = 100;
    /** 老服没有此标志，不能向它发送分仓操作。fillRegion 为空代表沿用共享仓。 */
    public boolean supportsRegions;
    public boolean supportsTracking;
    public boolean supportsLocks;
    public long lockRevision;
    public String buildingLockOwner = "";
    public String fillLockOwner = "";

    public String lockOwner(boolean fill) {
        return fill && separateRegions() ? fillLockOwner : buildingLockOwner;
    }

    public boolean locked(boolean fill) { return !lockOwner(fill).isBlank(); }
    public Region fillRegion;

    public record Region(boolean hasBox, String dim, int[] box, boolean loaded, int scanPercent) {
        public static Region unbound() {
            return new Region(false, "", new int[6], true, 100);
        }

        public Region withStatus(boolean ready, int percent) {
            return new Region(hasBox, dim, box, ready, percent);
        }

        public JsonObject toJson(boolean includeStatus) {
            JsonObject area = new JsonObject();
            area.addProperty("hasBox", hasBox);
            area.addProperty("dim", dim);
            JsonArray coords = new JsonArray();
            for (int value : box) coords.add(value);
            area.add("box", coords);
            if (includeStatus) {
                area.addProperty("loaded", loaded);
                area.addProperty("scan", scanPercent);
            }
            return area;
        }

        public static Region read(JsonObject area) {
            if (area == null || !area.has("hasBox") || !area.get("hasBox").getAsBoolean()) return unbound();
            JsonArray coords = area.getAsJsonArray("box");
            String dimension = optString(area, "dim");
            if (coords == null || coords.size() != 6 || dimension.isBlank()) return unbound();
            int[] bounds = new int[6];
            for (int i = 0; i < 3; i++) {
                int a = coords.get(i).getAsInt(), b = coords.get(i + 3).getAsInt();
                bounds[i] = Math.min(a,b);
                bounds[i+3] = Math.max(a,b);
            }
            return new Region(true, dimension, bounds, !area.has("loaded") || area.get("loaded").getAsBoolean(),
                    (int) optLong(area,"scan",100));
        }
    }

    public Region region(boolean fill) {
        return fill && fillRegion != null ? fillRegion : new Region(hasBox, dim, box, boxLoaded, scanPercent);
    }

    public boolean separateRegions() { return fillRegion != null; }


    public List<Row> rows = new ArrayList<>();

    /** 容器填充物那一套需求：和建筑材料分开认领、分开算缺口。 */
    public List<Row> fillRows = new ArrayList<>();
    /** 被忽略的填充物。 */
    public final java.util.LinkedHashSet<String> fillIgnored = new java.util.LinkedHashSet<>();
    /** 填充物样本 NBT（SNBT）：装了东西的潜影盒用它画带内容物的图标。 */
    public final java.util.LinkedHashMap<String, String> fillSamples = new java.util.LinkedHashMap<>();

    public boolean isFillIgnored(String itemId) {
        return itemId != null && this.fillIgnored.contains(itemId);
    }

    /** 填充物里没被忽略的行。 */
    public List<Row> fillVisibleRows() {
        List<Row> list = new ArrayList<>();
        for (Row row : this.fillRows) {
            if (!isFillIgnored(row.id())) {
                list.add(row);
            }
        }
        return list;
    }

    public long fillTotalNeed() {
        long sum = 0;
        for (Row row : this.fillRows) {
            if (!isFillIgnored(row.id())) {
                sum += row.need();
            }
        }
        return sum;
    }

    public long fillTotalMissing() {
        long sum = 0;
        for (Row row : this.fillRows) {
            if (!isFillIgnored(row.id())) {
                sum += row.missing();
            }
        }
        return sum;
    }

    /** 两页用同一顺序。同需求按物品 ID 排，部分入库、取出或背包变化时不跳行。 */
    private static final Comparator<Row> NEED_ORDER = Comparator.comparingInt(Row::need).reversed()
            .thenComparing(Row::id);

    public List<Row> sortedFillDisplay() {
        List<Row> list = new ArrayList<>(this.fillRows);
        list.sort(Comparator.comparingInt((Row row) -> isFillIgnored(row.id()) ? 2 : (row.done() ? 1 : 0))
                .thenComparing(NEED_ORDER));
        return list;
    }

    /** HUD 只显示未忽略且没齐的填充物。 */
    public List<Row> pendingFillByNeed() {
        List<Row> pending = missingRows(true, this.fillRows);
        pending.sort(NEED_ORDER);
        return pending;
    }

    /** 这份任务里被忽略的材料 id（忽略的不计入需求/缺口，HUD 里也不显示）。 */
    public final java.util.LinkedHashSet<String> ignored = new java.util.LinkedHashSet<>();

    public boolean isIgnored(String itemId) {
        return itemId != null && this.ignored.contains(itemId);
    }

    /** 界面用：忽略的行单独排到最后。 */
    public List<Row> visibleRows() {
        List<Row> list = new ArrayList<>();
        for (Row row : this.rows) {
            if (!isIgnored(row.id())) {
                list.add(row);
            }
        }
        return list;
    }

    /** 一个玩家对某种材料的认领。 */
    public record Claim(String player, int amount, int delivered) {
        public Claim(String player, int amount) { this(player, amount, 0); }
        public Claim {
            delivered = Math.clamp(delivered, 0, Math.max(0, amount));
        }
        public int remaining() { return amount - delivered; }
    }

    /** got 为本行已备总量，carried 只记录个人背包分给这一行的数量，绝不发往服务器。 */
    public record Row(String id, int need, int got, List<Claim> claims, int carried) {
        public Row(String id, int need, int got, List<Claim> claims) {
            this(id, need, got, claims, 0);
        }

        public int stored() {
            return got - carried;
        }

        public Row {
            claims = claims == null ? List.of() : List.copyOf(claims);
        }

        public int missing() {
            return Math.max(0, need - got);
        }

        public int warehouseMissing() {
            return Math.max(0, need - stored());
        }

        /** 个人背包只能抵扣本行中本人负责且仓库仍缺的部分。 */
        public int carriedLimit(String player) {
            if (player == null || player.isBlank()) return 0;
            return Math.min(warehouseMissing(), outstandingBy(player));
        }

        public int deliveredBy(String player) {
            for (Claim c : claims) if (c.player().equals(player)) return c.delivered();
            return 0;
        }

        public int outstandingBy(String player) {
            for (Claim c : claims) if (c.player().equals(player)) return c.remaining();
            return 0;
        }

        public int outstandingTotal() {
            int n = 0;
            for (Claim c : claims) n += c.remaining();
            return n;
        }

        /** 列表显示实际完成量，悬停仍可查看超额入库的数量。 */
        public int progressCount() {
            return Math.min(need, got);
        }

        public boolean done() {
            return got >= need;
        }

        public int claimTotal() {
            int sum = 0;
            for (Claim claim : this.claims) {
                sum += claim.amount();
            }
            return sum;
        }

        public int claimBy(String player) {
            if (player == null) {
                return 0;
            }
            for (Claim claim : this.claims) {
                if (player.equals(claim.player())) {
                    return claim.amount();
                }
            }
            return 0;
        }

        /** 已计入的背包属于认领份额。只从仓库缺口中减认领量，避免扣两次。 */
        public int unclaimedMissing() {
            return Math.max(0, warehouseMissing() - outstandingTotal());
        }
    }

    /** 保留完整品种键。建筑与填充共用一个品种时，任意一页未齐都计入还缺。 */
    public record KindCounts(int total, int building, int fill, int missing) {
        public int shared() {
            return building + fill - total;
        }
    }

    /** 从同一份快照计算两页进度，避免界面每帧重复遍历所有材料。 */
    public record Summary(KindCounts kinds, long totalNeed, long totalMissing, long fillTotalNeed, long fillTotalMissing) {
        public double progress() {
            return totalNeed == 0 ? 1.0 : (double) (totalNeed - totalMissing) / totalNeed;
        }

        public double fillProgress() {
            return fillTotalNeed == 0 ? 1.0 : (double) (fillTotalNeed - fillTotalMissing) / fillTotalNeed;
        }
    }

    public KindCounts kindCounts() {
        return summary().kinds();
    }

    public Summary summary() {
        long need = 0, left = 0, fillNeed = 0, fillLeft = 0;
        var building = new java.util.HashSet<String>();
        var fill = new java.util.HashSet<String>();
        var missing = new java.util.HashSet<String>();
        for (Row row : rows) {
            if (row.need() <= 0 || isIgnored(row.id())) continue;
            need += row.need();
            left += row.missing();
            building.add(row.id());
            if (!row.done()) missing.add(row.id());
        }
        for (Row row : fillRows) {
            if (row.need() <= 0 || isFillIgnored(row.id())) continue;
            fillNeed += row.need();
            fillLeft += row.missing();
            fill.add(row.id());
            if (!row.done()) missing.add(row.id());
        }
        int buildCount = building.size();
        building.addAll(fill);
        return new Summary(new KindCounts(building.size(), buildCount, fill.size(), missing.size()),
                need, left, fillNeed, fillLeft);
    }

    public boolean isEmpty() {
        return this.rows.isEmpty() && this.fillRows.isEmpty();
    }

    /** 忽略的材料不计入合计。 */
    public long totalNeed() {
        long sum = 0;
        for (Row row : this.rows) {
            if (!isIgnored(row.id())) {
            sum += row.need();
            }
        }
        return sum;
    }

    public long totalMissing() {
        long sum = 0;
        for (Row row : this.rows) {
            if (!isIgnored(row.id())) {
            sum += row.missing();
            }
        }
        return sum;
    }

    public long totalStored() {
        long sum = 0;
        for (Row row : this.rows) {
            if (!isIgnored(row.id())) {
            sum += row.got();
            }
        }
        return sum;
    }

    public boolean hasVisibleClaim(String me) {
        for (Row row : this.rows) if (!isIgnored(row.id()) && row.claimBy(me) > 0) return true;
        for (Row row : this.fillRows) if (!isFillIgnored(row.id()) && row.claimBy(me) > 0) return true;
        return false;
    }

    public boolean allComplete() {
        return !isEmpty() && totalMissing() == 0 && fillTotalMissing() == 0;
    }

    public double fillProgress() {
        long need = fillTotalNeed();
        return need == 0 ? 1.0 : (double) (need - fillTotalMissing()) / need;
    }

    /** 保留合计供旧接口使用。界面各自展示两类进度。 */
    public double combinedProgress() {
        long total = totalNeed() + fillTotalNeed();
        return total == 0 ? 1.0 : 1.0 - (double) (totalMissing() + fillTotalMissing()) / total;
    }

    public double progress() {
        long need = this.totalNeed();
        if (need <= 0) {
            return 1.0;
        }
        return Math.max(0.0, Math.min(1.0, (double) (need - this.totalMissing()) / (double) need));
    }

    /** 全选和一键认领共用整张已排序列表，不受可见区域和网络分批大小影响。 */
    public List<Row> missingRows(boolean fill, List<Row> display) {
        List<Row> result = new ArrayList<>();
        for (Row row : display) {
            if (!row.done() && !(fill ? isFillIgnored(row.id()) : isIgnored(row.id()))) result.add(row);
        }
        return result;
    }

    /** 缺得最多的排前面；missingOnly=true 时只保留还缺的项。 */
    public List<Row> sortedRows(boolean missingOnly) {
        List<Row> list = new ArrayList<>();
        for (Row row : this.rows) {
            if (!missingOnly || !row.done()) {
                list.add(row);
            }
        }
        list.sort(Comparator.comparingInt(Row::missing).reversed()
                .thenComparing(NEED_ORDER));
        return list;
    }

    // 从个人视图重新计算时也始终以仓库为准，避免带入上一次的背包数量。
    private Board warehouseSource;

    /** 两页只使用当前玩家的一份背包。同一物品先分给本人认领的建筑行。 */
    public Board displayWithCarried(String player, Map<String, Integer> counts) {
        if (warehouseSource != null) return warehouseSource.displayWithCarried(player, counts);
        if (player == null || player.isBlank() || counts == null || counts.isEmpty()) return this;
        Board view = new Board();
        view.id = id;
        view.name = name;
        view.fileName = fileName;
        view.multiplier = multiplier;
        view.editor = editor;
        view.dim = dim;
        view.hasBox = hasBox;
        view.boxLoaded = boxLoaded;
        view.scanPercent = scanPercent;
        view.supportsRegions = supportsRegions;
        view.supportsTracking = supportsTracking;
        view.supportsLocks = supportsLocks;
        view.lockRevision = lockRevision;
        view.buildingLockOwner = buildingLockOwner;
        view.fillLockOwner = fillLockOwner;
        view.fillRegion = fillRegion;
        view.box = box.clone();
        view.ignored.addAll(ignored);
        view.fillIgnored.addAll(fillIgnored);
        view.fillSamples.putAll(fillSamples);
        view.warehouseSource = this;
        Map<String, Integer> left = new java.util.HashMap<>(counts);
        for (Row row : rows) {
            view.rows.add(isIgnored(row.id()) ? row : allocateCarried(row, player, left));
        }
        for (Row row : fillRows) {
            view.fillRows.add(isFillIgnored(row.id()) ? row : allocateCarried(row, player, left));
        }
        return view;
    }

    private static Row allocateCarried(Row row, String player, Map<String, Integer> left) {
        int available = left.getOrDefault(row.id(), 0);
        if (available <= 0) return row;
        int add = Math.min(available, row.carriedLimit(player));
        if (add <= 0) return row;
        left.put(row.id(), available - add);
        return new Row(row.id(), row.need(), row.stored() + add, row.claims(), add);
    }

    /**
     * 界面用：还缺的按需求从大到小，**收齐的排到最后**（不隐藏，方便回看）。
     */
    public List<Row> sortedForDisplay() {
        List<Row> list = new ArrayList<>(this.rows);
        list.sort(Comparator.comparingInt((Row row) -> isIgnored(row.id()) ? 2 : (row.done() ? 1 : 0))
                .thenComparing(NEED_ORDER));
        return list;
    }

    public List<Row> sortedByNeed(boolean missingOnly) {
        List<Row> list = new ArrayList<>();
        for (Row row : this.rows) {
            if (!missingOnly || !row.done()) {
                list.add(row);
            }
        }
        // 只按「需求」排，需求一样就按 id：和收集进度完全无关，扫多少轮都不会动
        list.sort(NEED_ORDER);
        return list;
    }

    public String toJson() { return toJsonObject(true).toString(); }

    public JsonObject toJsonObject(boolean includeRows) {
        JsonObject root = new JsonObject();
        root.addProperty("kind", "board");
        root.addProperty("multiplier", this.multiplier);
        root.addProperty("id", this.id == null ? "" : this.id);
        root.addProperty("name", this.name == null ? "" : this.name);
        root.addProperty("file", this.fileName == null ? "" : this.fileName);
        root.addProperty("hasBox", this.hasBox);
        root.addProperty("loaded", this.boxLoaded);
        root.addProperty("dim", this.dim == null ? "" : this.dim);
        root.addProperty("editor", this.editor == null ? "" : this.editor);
        root.addProperty("scan", this.scanPercent);
        if (supportsLocks) {
            JsonObject locks = new JsonObject();
            locks.addProperty("rev", lockRevision);
            if (locked(false)) locks.addProperty("block", buildingLockOwner);
            if (separateRegions() && locked(true)) locks.addProperty("fill", fillLockOwner);
            root.add("locks", locks);
        }
        if (supportsTracking) root.addProperty("tracking", true);
        if (supportsRegions) root.addProperty("pageRegions", true);
        if (fillRegion != null) root.add("fillRegion", fillRegion.toJson(true));

        JsonArray boxArray = new JsonArray();
        for (int value : this.box) {
            boxArray.add(value);
        }
        root.add("box", boxArray);

        JsonArray items = new JsonArray();
        if (includeRows) for (Row row : this.rows) {
            JsonArray entry = new JsonArray();
            entry.add(row.id());
            entry.add(row.need());
            entry.add(row.stored());
            JsonArray claims = new JsonArray();
            for (Claim claim : row.claims()) {
                JsonArray pair = new JsonArray();
                pair.add(claim.player());
                pair.add(claim.amount());
                if (claim.delivered() > 0) pair.add(claim.delivered());
                claims.add(pair);
            }
            entry.add(claims);
            items.add(entry);
        }
        if (!this.ignored.isEmpty()) {
            JsonArray ignoreArray = new JsonArray();
            for (String itemId : this.ignored) {
                ignoreArray.add(itemId);
            }
            root.add("ignore", ignoreArray);
        }
        if (includeRows) root.add("items", items);
        if (includeRows && !this.fillRows.isEmpty()) {
            JsonArray fillItems = new JsonArray();
            for (Row row : this.fillRows) {
                JsonArray entry = new JsonArray();
                entry.add(row.id());
                entry.add(row.need());
                entry.add(row.stored());
                JsonArray fillClaims = new JsonArray();
                for (Claim claim : row.claims()) {
                    JsonArray pair = new JsonArray();
                    pair.add(claim.player());
                    pair.add(claim.amount());
                    if (claim.delivered() > 0) pair.add(claim.delivered());
                    fillClaims.add(pair);
                }
                entry.add(fillClaims);
                fillItems.add(entry);
            }
            root.add("fill", fillItems);
        }
        if (!this.fillIgnored.isEmpty()) {
            JsonArray fillIgnoreArray = new JsonArray();
            for (String itemId : this.fillIgnored) {
                fillIgnoreArray.add(itemId);
            }
            root.add("fillIgnore", fillIgnoreArray);
        }
        if (!this.fillSamples.isEmpty()) {
            JsonObject samplesJson = new JsonObject();
            for (java.util.Map.Entry<String, String> entry : this.fillSamples.entrySet()) {
                samplesJson.addProperty(entry.getKey(), entry.getValue());
            }
            root.add("fillSamples", samplesJson);
        }
        return root;
    }

    public static Board fromJson(String json) {
        if (json == null || json.isBlank()) return new Board();
        try {
            return fromJsonObject(JsonParser.parseString(json).getAsJsonObject());
        } catch (RuntimeException ignored) {
            return new Board();
        }
    }

    /** 复用消息分发时解析的 JSON。失败时让缓存保留上次完整快照。 */
    public static Board fromJsonObject(JsonObject root) {
        Board board = new Board();
        board.id = optString(root, "id");
        board.multiplier = Math.max(1, (int) optLong(root, "multiplier", 1));
        board.name = optString(root, "name");
        board.fileName = optString(root, "file");
        board.hasBox = root.has("hasBox") && root.get("hasBox").getAsBoolean();
        board.boxLoaded = !root.has("loaded") || root.get("loaded").getAsBoolean();
        board.dim = optString(root, "dim");
        board.editor = optString(root, "editor");
        board.scanPercent = (int) optLong(root, "scan", 100);
        if (root.has("locks") && root.get("locks").isJsonObject()) {
            JsonObject locks = root.getAsJsonObject("locks");
            board.supportsLocks = true;
            board.lockRevision = optLong(locks, "rev", 0);
            board.buildingLockOwner = optString(locks, "block");
            board.fillLockOwner = optString(locks, "fill");
        }
        board.supportsTracking = root.has("tracking") && root.get("tracking").getAsBoolean();
        board.supportsRegions = root.has("pageRegions") && root.get("pageRegions").getAsBoolean();
        if (root.has("fillRegion")) board.fillRegion = Region.read(root.getAsJsonObject("fillRegion"));

        if (root.has("box") && root.get("box").isJsonArray()) {
            JsonArray boxArray = root.getAsJsonArray("box");
            int[] box = new int[6];
            for (int i = 0; i < 6 && i < boxArray.size(); i++) {
                box[i] = boxArray.get(i).getAsInt();
            }
            board.box = box;
        }

        if (root.has("ignore") && root.get("ignore").isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray("ignore")) {
                if (!element.isJsonNull()) {
                    board.ignored.add(element.getAsString());
                }
            }
        }
        readRows(root, "items", board.rows);
        if (root.has("fillIgnore") && root.get("fillIgnore").isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray("fillIgnore")) {
                if (!element.isJsonNull()) {
                    board.fillIgnored.add(element.getAsString());
                }
            }
        }
        readRows(root, "fill", board.fillRows);
        if (root.has("fillSamples") && root.get("fillSamples").isJsonObject()) {
            for (java.util.Map.Entry<String, JsonElement> entry
                    : root.getAsJsonObject("fillSamples").entrySet()) {
                try {
                    board.fillSamples.put(entry.getKey(), entry.getValue().getAsString());
                } catch (Throwable ignored) {
                    // 坏样本丢掉
                }
            }
        }
        return board;
    }

    private static void readRows(JsonObject root, String key, List<Row> rows) {
        if (!root.has(key)) return;
        for (JsonElement element : root.getAsJsonArray(key)) {
            JsonArray entry = element.getAsJsonArray();
            String id = entry.get(0).getAsString();
            int need = Math.max(0, entry.get(1).getAsInt());
            int got = entry.size() > 2 ? Math.max(0, entry.get(2).getAsInt()) : 0;
            List<Claim> claims = List.of();
            if (entry.size() > 3 && entry.get(3).isJsonArray()) {
                JsonArray people = entry.get(3).getAsJsonArray();
                if (people.size() > 0) claims = new ArrayList<>(people.size());
                for (JsonElement person : people) {
                    JsonArray pair = person.getAsJsonArray();
                    claims.add(new Claim(pair.get(0).getAsString(), Math.max(0, pair.get(1).getAsInt()),
                            pair.size() > 2 ? pair.get(2).getAsInt() : 0));
                }
            }
            rows.add(new Row(id, need, got, claims));
        }
    }

    private static long optLong(JsonObject object, String key, long fallback) {
        try {
            return object.has(key) ? object.get(key).getAsLong() : fallback;
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static String optString(JsonObject object, String key) {
        try {
            return object.has(key) ? object.get(key).getAsString() : "";
        } catch (Throwable t) {
            return "";
        }
    }
}
