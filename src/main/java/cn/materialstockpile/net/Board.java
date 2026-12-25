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
    public record Claim(String player, int amount) {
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

        /** 还没人认领的缺口。 */
        public int unclaimedMissing() {
            return Math.max(0, missing() - claimTotal());
        }
    }

    /** 保留完整品种键。建筑与填充共用一个品种时，任意一页未齐都计入还缺。 */
    public record KindCounts(int total, int building, int fill, int missing) {
        public int shared() {
            return building + fill - total;
        }
    }

    public KindCounts kindCounts() {
        var building = new java.util.HashSet<String>();
        var fill = new java.util.HashSet<String>();
        var missing = new java.util.HashSet<String>();
        for (Row row : rows) {
            if (row.need() <= 0 || isIgnored(row.id())) continue;
            building.add(row.id());
            if (!row.done()) missing.add(row.id());
        }
        for (Row row : fillRows) {
            if (row.need() <= 0 || isFillIgnored(row.id())) continue;
            fill.add(row.id());
            if (!row.done()) missing.add(row.id());
        }
        int buildCount = building.size();
        building.addAll(fill);
        return new KindCounts(building.size(), buildCount, fill.size(), missing.size());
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

    /** 0.0 ~ 1.0，按「需求 - 缺口」算，多出来的存货不会让进度超过 100%。 */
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

    /** 个人视图的两页共用同一份背包，不修改服务器下发的原始快照。 */
    public Board displayWithCarried(Map<String, Integer> counts) {
        return withCarried(counts);
    }

    public Board withCarried(Map<String, Integer> counts) {
        // Row 是不可变的。共享旧行，只有带额外数量的行才新建，绝不把背包写回仓库快照。
        if (counts.isEmpty()) return this;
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
        view.box = box.clone();
        view.ignored.addAll(ignored);
        view.fillIgnored.addAll(fillIgnored);
        view.fillSamples.putAll(fillSamples);
        view.rows.addAll(rows);
        view.fillRows.addAll(fillRows);
        view.addStored(counts);
        return view;
    }

    /**
     * 把「身上带着的材料」并进已收集数量（只用于显示，不改存档）。
     *
     * <p>{@code extra} 是 物品 id -> 数量；不在板子上的物品会被忽略。
     */
    public void addStored(Map<String, Integer> extra) {
        // 建筑页先补缺口，剩余数量给填充页。忽略项不消耗背包。
        if (extra == null || extra.isEmpty()) return;
        java.util.Set<String> fillIds = new java.util.HashSet<>();
        for (Row row : this.fillRows) {
            if (!isFillIgnored(row.id())) fillIds.add(row.id());
        }
        Map<String, Integer> left = new java.util.HashMap<>(extra);
        this.rows.replaceAll(row -> {
            if (isIgnored(row.id())) return row;
            int count = left.getOrDefault(row.id(), 0);
            int add = fillIds.contains(row.id()) ? Math.min(count, row.missing()) : count;
            if (add <= 0) return row;
            left.put(row.id(), count - add);
            return withExtra(row, add);
        });
        this.fillRows.replaceAll(row -> isFillIgnored(row.id()) ? row
                : withExtra(row, left.getOrDefault(row.id(), 0)));
    }

    private static Row withExtra(Row row, int add) {
        if (add <= 0) return row;
        int total = (int) Math.min(Integer.MAX_VALUE, (long) row.got() + add);
        return new Row(row.id(), row.need(), total, row.claims(), total - row.stored());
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

    public String toJson() {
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

        JsonArray boxArray = new JsonArray();
        for (int value : this.box) {
            boxArray.add(value);
        }
        root.add("box", boxArray);

        JsonArray items = new JsonArray();
        for (Row row : this.rows) {
            JsonArray entry = new JsonArray();
            entry.add(row.id());
            entry.add(row.need());
            entry.add(row.stored());
            JsonArray claims = new JsonArray();
            for (Claim claim : row.claims()) {
                JsonArray pair = new JsonArray();
                pair.add(claim.player());
                pair.add(claim.amount());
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
        root.add("items", items);
        if (!this.fillRows.isEmpty()) {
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
        return root.toString();
    }

    public static Board fromJson(String json) {
        Board board = new Board();
        if (json == null || json.isBlank()) {
            return board;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                return board;
            }
            JsonObject root = parsed.getAsJsonObject();
            board.id = optString(root, "id");
            board.multiplier = Math.max(1, (int) optLong(root, "multiplier", 1));
            board.name = optString(root, "name");
            board.fileName = optString(root, "file");
            board.hasBox = root.has("hasBox") && root.get("hasBox").getAsBoolean();
            board.boxLoaded = !root.has("loaded") || root.get("loaded").getAsBoolean();
            board.dim = optString(root, "dim");
            board.editor = optString(root, "editor");
            board.scanPercent = (int) optLong(root, "scan", 100);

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
            if (root.has("items") && root.get("items").isJsonArray()) {
                for (JsonElement element : root.getAsJsonArray("items")) {
                    if (!element.isJsonArray()) {
                        continue;
                    }
                    JsonArray entry = element.getAsJsonArray();
                    if (entry.size() < 2) {
                        continue;
                    }
                    String id = entry.get(0).getAsString();
                    int need = Math.max(0, entry.get(1).getAsInt());
                    int got = entry.size() > 2 ? Math.max(0, entry.get(2).getAsInt()) : 0;
                    List<Claim> claims = new ArrayList<>();
                    if (entry.size() > 3 && entry.get(3).isJsonArray()) {
                        for (JsonElement claimElement : entry.get(3).getAsJsonArray()) {
                            if (!claimElement.isJsonArray()) {
                                continue;
                            }
                            JsonArray pair = claimElement.getAsJsonArray();
                            if (pair.size() >= 2) {
                                claims.add(new Claim(pair.get(0).getAsString(), Math.max(0, pair.get(1).getAsInt())));
                            }
                        }
                    }
                    board.rows.add(new Row(id, need, got, claims));
                }
            }
            if (root.has("fillIgnore") && root.get("fillIgnore").isJsonArray()) {
                for (JsonElement element : root.getAsJsonArray("fillIgnore")) {
                    if (!element.isJsonNull()) {
                        board.fillIgnored.add(element.getAsString());
                    }
                }
            }
            if (root.has("fill") && root.get("fill").isJsonArray()) {
                for (JsonElement element : root.getAsJsonArray("fill")) {
                    if (!element.isJsonArray()) {
                        continue;
                    }
                    JsonArray entry = element.getAsJsonArray();
                    if (entry.size() < 2) {
                        continue;
                    }
                    String fillId = entry.get(0).getAsString();
                    int fillNeed = Math.max(0, entry.get(1).getAsInt());
                    int fillGot = entry.size() > 2 ? Math.max(0, entry.get(2).getAsInt()) : 0;
                    List<Claim> fillClaims = new ArrayList<>();
                    if (entry.size() > 3 && entry.get(3).isJsonArray()) {
                        for (JsonElement claimElement : entry.get(3).getAsJsonArray()) {
                            if (!claimElement.isJsonArray()) {
                                continue;
                            }
                            JsonArray pair = claimElement.getAsJsonArray();
                            if (pair.size() >= 2) {
                                fillClaims.add(new Claim(pair.get(0).getAsString(),
                                        Math.max(0, pair.get(1).getAsInt())));
                            }
                        }
                    }
                    board.fillRows.add(new Row(fillId, fillNeed, fillGot, fillClaims));
                }
            }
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
        } catch (Throwable ignored) {
        }
        return board;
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
