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
    public final transient WarehouseIndex scan = new WarehouseIndex();
    // 原始坐标保留给建筑仓或旧版共享仓。null 表示共享，unbound 表示独立但尚未绑定。
    private Board.Region fillRegion;
    // 共享仓的两页只使用 buildingLock。玩家 UUID 只保存在服务端，客户端只接收显示名。
    private record BindingLock(java.util.UUID owner, String name) {
        JsonObject save() {
            JsonObject data = new JsonObject();
            data.addProperty("owner", owner.toString());
            data.addProperty("name", name);
            return data;
        }

        static BindingLock read(JsonObject root, String key) {
            if (!root.has(key) || !root.get(key).isJsonObject()) return null;
            var saved = root.getAsJsonObject(key);
            try {
                var uuid = java.util.UUID.fromString(stringOr(saved, "owner", ""));
                String name = stringOr(saved, "name", "");
                return new BindingLock(uuid, name.isBlank() ? "未知玩家" : name);
            } catch (IllegalArgumentException malformed) {
                // 记录损坏时保留保护，允许管理员解锁。
                return new BindingLock(new java.util.UUID(0, 0), "未知玩家");
            }
        }
    }
    private BindingLock buildingLock, fillLock;
    private long lockRevision;
    public final transient WarehouseIndex fillScan = new WarehouseIndex(true);
    public final transient Map<String, Integer> fillStored = new HashMap<>();
    public transient long lastScanMillis;
    public transient boolean dirty;
    public transient boolean contributionsDirty;
    private final DeliveryLedger building = new DeliveryLedger();
    private final DeliveryLedger filling = new DeliveryLedger();

    private DeliveryLedger ledger(String list) { return isFillList(list) ? filling : building; }
    public WarehouseIndex index(boolean fill) { return fill && separateRegions() ? fillScan : scan; }
    public int deliveredBy(String list, String item, String player) { return ledger(list).paid(item, player); }

    private int outstandingTotal(String list, String item) {
        return claimedTotal(list, item) - ledger(list).paidTotal(item);
    }

    /** 一次只确认本页、本物品、本人的剩余份额，且不得超出实际可分配的入库。 */
    public int confirmDelivery(String list, String item, String player) {
        if (!LIST_BLOCK.equals(list) && !LIST_FILL.equals(list)) return 0;
        if (!index(isFillList(list)).settled()) return 0;
        return credit(list, item, player, Integer.MAX_VALUE);
    }

    private int credit(String list, String item, String player, int max) {
        if (ignoredOf(list).contains(item)) return 0;
        int n = ledger(list).credit(item, player, claimedBy(list, item, player), allocated(list, item), max);
        if (n > 0) {
            version++;
            dirty = contributionsDirty = true;
        }
        return n;
    }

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
        building.retain(claims.keySet());
        filling.retain(fillClaims.keySet());
        building.rebase();
        filling.rebase();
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
        if (!separateRegions() && previous != factor) {
            for (String id : fillRequired.keySet()) if (required.containsKey(id)) resetAllocation(id);
        }
        this.version++;
        return null;
    }

    private String validateTargets(Map<String, Integer> blocks, Map<String, Integer> fill,
                                   int previous, int factor) {
        if (factor < 1 || factor > MAX_NEED) return "备货倍数必须是 1 到 " + MAX_NEED + " 的整数。";
        if (blocks.isEmpty()) return "任务里没有建筑材料。";
        for (String list : List.of(LIST_BLOCK, LIST_FILL)) {
            Map<String, Integer> entries = isFillList(list) ? fill : blocks;
            for (var entry : entries.entrySet()) {
                int n = entry.getValue();
                if (n <= 0 || n % previous != 0) return "材料数量无效，请重新导入投影。";
                long target = (long) (n / previous) * factor;
                if (target > MAX_NEED) {
                    return entry.getKey() + " 超过单项上限，最多可设 " + MAX_NEED / (n / previous) + " 倍。";
                }
                if (outstandingTotal(list, entry.getKey()) > target) {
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

    /** 分仓独立计数。只有共享仓需要先分配建筑、再把余量给填充。 */
    private int allocated(String list, String id) {
        if (separateRegions()) {
            var inventory = isFillList(list) ? fillStored : stored;
            return Math.max(0, inventory.getOrDefault(id, 0));
        }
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

    /** 两张需求表按完整物品键合并，忽略项仅在所属页排除。 */
    public int totalRequiredKinds() {
        int count = 0;
        for (var entry : required.entrySet()) {
            if (entry.getValue() > 0 && !ignored.contains(entry.getKey())) count++;
        }
        for (var entry : fillRequired.entrySet()) {
            String key = entry.getKey();
            if (entry.getValue() <= 0 || fillIgnored.contains(key)) continue;
            if (ignored.contains(key) || required.getOrDefault(key, 0) <= 0) count++;
        }
        return count;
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
        int wanted = Math.max(deliveredBy(list, itemId, playerName), Math.min(amount, MAX_CLAIM));
        int mine = this.claimedBy(list, itemId, playerName);
        int outstanding = outstandingTotal(list, itemId);
        int missing = Math.max(0, need - allocated(list, itemId));
        if (wanted > mine && (long) outstanding + wanted - mine > missing) {
            return String.format("当前还缺 %d，已分配待交 %d，你还能增加 %d",
                    missing, outstanding, Math.max(0, missing - outstanding));
        }

        LinkedHashMap<String, LinkedHashMap<String, Integer>> claimMap = claimsOf(list);
        if (wanted == 0) {
            LinkedHashMap<String, Integer> byPlayer = claimMap.get(itemId);
            if (byPlayer != null) {
                byPlayer.remove(playerName);
                if (byPlayer.isEmpty()) {
                    claimMap.remove(itemId);
                    ledger(list).remove(itemId);
                }
            }
        } else {
            ledger(list).start(itemId, index(isFillList(list)).settled() ? allocated(list, itemId) : -1);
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
            if (!separateRegions()) resetAllocation(itemId);
            else resetAllocation(list, itemId);
            this.version++;
        }
        return changed;
    }

    private void resetAllocation(String id) {
        resetAllocation(LIST_BLOCK, id);
        resetAllocation(LIST_FILL, id);
    }

    private void resetAllocation(String list, String id) {
        ledger(list).rebase(id, index(isFillList(list)).settled() ? allocated(list, id) : -1);
    }

    public void replaceStored(Map<String, Integer> newStored) { replaceStored(false, newStored); }
    public void replaceStored(boolean fill, Map<String, Integer> newStored) {
        publishInventory(fill, newStored, Map.of());
    }

    // 只在扫描器发布完整一批库存时确认。双仓同种分别算，共享仓先分配给建筑。
    void publishInventory(boolean fill, Map<String,Integer> counts,
                          Map<String, LinkedHashMap<String,Integer>> deposits) {
        Map<String,Integer> inventory = fill ? fillStored : stored;
        Map<String,Integer> previous = new HashMap<>();
        for (var item : deposits.keySet()) previous.put(item, inventory.getOrDefault(item, 0));
        if (!inventory.equals(counts)) {
            inventory.clear();
            inventory.putAll(counts);
            version++;
            dirty = true;
        }
        if (!fill) reconcile(LIST_BLOCK);
        if (fill || !separateRegions()) reconcile(LIST_FILL);
        deposits.forEach((item, byPlayer) -> {
            int old = previous.get(item);
            int available = Math.max(0, counts.getOrDefault(item, 0) - old);
            if (available == 0) return;
            long direct = 0;
            for (int n : byPlayer.values()) direct += Math.max(0, n);
            // 同批有人取出、其他来源补入，且无法确定实际留下的是哪一笔时，保留给人工确认。
            if (direct == 0 || direct > available) return;
            int blockRoom = fill || ignored.contains(item) ? 0 :
                    Math.max(0, required.getOrDefault(item, 0) - old);
            if (!separateRegions() && blockRoom > 0 && blockRoom < available
                    && (direct != available || byPlayer.size() > 1)) return;
            for (var entry : byPlayer.entrySet()) {
                int added = entry.getValue();
                if (added <= 0) continue;
                int toBlock = Math.min(blockRoom, added);
                if (toBlock > 0) credit(LIST_BLOCK, item, entry.getKey(), toBlock);
                if ((fill || !separateRegions()) && added > toBlock)
                    credit(LIST_FILL, item, entry.getKey(), added - toBlock);
                blockRoom -= toBlock;
                available -= added;
                if (available == 0) break;
            }
        });
    }

    private void reconcile(String list) {
        for (String id : claimsOf(list).keySet()) {
            if (ledger(list).observe(id, allocated(list, id))) contributionsDirty = true;
        }
    }

    /** 生成给客户端的详情。 */
    public Board snapshot() {
        Board board = new Board();
        board.id = this.id;
        board.multiplier = this.multiplier;
        board.name = this.name;
        board.fileName = this.fileName;
        board.hasBox = this.hasBox;
        board.supportsRegions = true;
        board.supportsTracking = true;
        board.supportsLocks = true;
        board.lockRevision = lockRevision;
        board.buildingLockOwner = lockOwner(false);
        board.fillLockOwner = separateRegions() ? lockOwner(true) : "";
        if (separateRegions()) {
            board.fillRegion = fillRegion.withStatus(!fillScan.waitingForChunk, StockpileScanner.percent(this, true));
        }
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
                    claims.add(new Board.Claim(claim.getKey(), claim.getValue(), building.paid(itemId, claim.getKey())));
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
                    claims.add(new Board.Claim(claim.getKey(), claim.getValue(), filling.paid(itemId, claim.getKey())));
                }
            }
            board.fillRows.add(new Board.Row(itemId, entry.getValue(), allocated(LIST_FILL, itemId), claims));
        }
        return board;
    }

    private static int[] normalize(int[] raw) {
        int[] bounds = new int[6];
        for (int i = 0; i < 3; i++) {
            bounds[i] = Math.min(raw[i],raw[i+3]);
            bounds[i+3] = Math.max(raw[i],raw[i+3]);
        }
        return bounds;
    }

    public void setBox(int[] raw) {
        if (raw != null && raw.length >= 6) box = normalize(raw);
    }

    public boolean separateRegions() {
        return fillRegion != null;
    }

    /** 扫描器只注册真实区域，共享模式下不重复注册第二个索引。 */
    public boolean hasRegion(boolean fill) {
        return fill ? separateRegions() && fillRegion.hasBox() : hasBox;
    }

    public int[] regionBox(boolean fill) {
        return fill && separateRegions() ? fillRegion.box() : box;
    }

    public String regionDim(boolean fill) {
        return fill && separateRegions() ? fillRegion.dim() : dim;
    }

    private Board.Region location(boolean fill) {
        return fill && separateRegions() ? fillRegion : new Board.Region(hasBox,dim,box,true,100);
    }

    private BindingLock bindingLock(boolean fill) {
        return fill && separateRegions() ? fillLock : buildingLock;
    }

    public String lockOwner(boolean fill) {
        var current = bindingLock(fill);
        return current == null ? "" : current.name();
    }

    public boolean hasLockedRegion() { return buildingLock != null || fillLock != null; }

    private void putLock(boolean fill, BindingLock lock) {
        if (fill && separateRegions()) fillLock = lock;
        else buildingLock = lock;
    }

    /** 只有绑定或锁操作才推进 lockRevision，日常清点和认领不会打断二次确认。 */
    public String changeLock(JsonObject request, java.util.UUID actor, String name, boolean operator) {
        String list = stringOr(request, "list", "");
        if (!LIST_FILL.equals(list) && !LIST_BLOCK.equals(list)) return "请选择建筑材料或容器材料。";
        boolean fill = isFillList(list);
        Board.Region current = location(fill);
        if (!current.hasBox()) return "请先绑定本页仓库。";
        if (!id.equals(stringOr(request, "id", "")) || actor == null || name == null || name.isBlank())
            return "任务或玩家信息无效。";
        boolean lock;
        try {
            var target = Board.Region.read(request.getAsJsonObject("area"));
            if (request.get("lockRev").getAsLong() != lockRevision
                    || request.get("separate").getAsBoolean() != separateRegions()
                    || !target.hasBox() || !target.dim().equals(current.dim())
                    || !java.util.Arrays.equals(target.box(), current.box())) {
                return "仓库绑定或锁定状态已变化，请重新确认。";
            }
            var desired = request.getAsJsonPrimitive("lock");
            if (!desired.isBoolean()) return "锁定请求无效。";
            lock = desired.getAsBoolean();
        } catch (RuntimeException invalid) {
            return "锁定请求不完整，请刷新后重试。";
        }
        var owner = bindingLock(fill);
        if (lock && owner != null) return "仓库已由 " + owner.name() + " 锁定。";
        if (!lock) {
            if (owner == null) return "本页仓库尚未锁定。";
            if (!operator && !actor.equals(owner.owner())) return "仅锁定人 " + owner.name() + " 或服务器管理员可解锁。";
        }
        putLock(fill, lock ? new BindingLock(actor, name) : null);
        lockRevision++;
        version++;
        dirty = true;
        return null;
    }

    private static boolean intersects(Board.Region a, Board.Region b) {
        if (!a.hasBox() || !b.hasBox() || !a.dim().equals(b.dim())) return false;
        for (int i = 0; i < 3; i++) {
            if (a.box()[i] > b.box()[i+3] || b.box()[i] > a.box()[i+3]) return false;
        }
        return true;
    }

    /** 兼容旧版共享仓。已有独立仓库时，旧客户端不能覆盖它。 */
    public boolean applyRegion(String dim, int[] raw, long maxVolume) {
        if (hasLockedRegion() || separateRegions() || raw == null || raw.length < 6 || volumeOf(raw) > maxVolume) return false;
        if (hasBox && java.util.Objects.equals(this.dim, dim) && java.util.Arrays.equals(box, normalize(raw))) return true;
        building.rebase();
        filling.rebase();
        setBox(raw);
        this.dim = dim == null ? "" : dim;
        hasBox = true;
        lockRevision++;
        version++;
        invalidateScan();
        return true;
    }

    /** 返回错误时不修改任一仓库。完全相同的范围合并为一份共享库存。 */
    public String bindRegion(String list, String dimension, int[] raw) {
        if (dimension == null || dimension.isBlank() || raw == null || raw.length != 6) return "选区或维度无效。";
        if (volumeOf(raw) > StockpileScanner.MAX_VOLUME) return "单个仓库选区不能超过 "
                + cn.materialstockpile.util.ItemIds.count(StockpileScanner.MAX_VOLUME) + " 格。";
        return updateRegion(list, new Board.Region(true, dimension, normalize(raw), true, 0));
    }

    /** 新客户端在同一次服务端操作内绑定并上锁，不发布中间未锁定的快照。 */
    public String bindAndLock(String list, String dimension, int[] raw, java.util.UUID actor, String name) {
        if (actor == null || name == null || name.isBlank()) return "拿不到锁定人信息。";
        long before = lockRevision;
        String error = bindRegion(list, dimension, raw);
        if (error == null && lockRevision != before) putLock(isFillList(list), new BindingLock(actor, name));
        return error;
    }

    public String clearRegion(String list) {
        return updateRegion(list, Board.Region.unbound());
    }

    private String updateRegion(String list, Board.Region next) {
        if (!LIST_FILL.equals(list) && !LIST_BLOCK.equals(list)) return "请选择建筑材料或容器材料。";
        boolean fill = isFillList(list);
        Board.Region other = location(!fill);
        Board.Region old = location(fill);
        if (next.hasBox() && old.hasBox() && old.dim().equals(next.dim())
                && java.util.Arrays.equals(old.box(), next.box())) return null;
        if (bindingLock(fill) != null) return "该仓库已由 " + lockOwner(fill) + " 锁定，请先解锁。";
        if (!next.hasBox() && !old.hasBox()) return "本页尚未绑定仓库。";
        boolean shared = intersects(next, other);
        if (shared && !java.util.Arrays.equals(next.box(),other.box())) {
            return "选区与另一页仓库重叠。请分开框选，或选完全相同的范围共享库存。";
        }
        if (shared && bindingLock(!fill) != null) return "另一页仓库已锁定，请先解锁再合并为共享仓。";
        if (shared || !separateRegions()) {
            building.rebase();
            filling.rebase();
        } else ledger(list).rebase();
        if (shared) {
            hasBox = true;
            box = next.box();
            dim = next.dim();
            fillRegion = null;
            invalidateScan();
        } else {
            boolean wasShared = !separateRegions();
            if (wasShared) {
                // 保留未改动那一面的原有位置与最近库存。切换过滤规则后重建索引。
                fillRegion = location(false);
                if (!fill && other.hasBox()) {
                    fillStored.putAll(stored);
                    fillStored.keySet().retainAll(fillRequired.keySet());
                    fillScan.waitingForChunk = scan.waitingForChunk;
                } else if (fill) {
                    boolean waiting = scan.waitingForChunk;
                    stored.keySet().retainAll(required.keySet());
                    scan.reset();
                    scan.waitingForChunk = waiting;
                }
            }
            if (fill) {
                fillRegion = next;
                fillScan.reset();
                fillStored.clear();
            } else {
                hasBox = next.hasBox();
                dim = next.dim();
                box = next.box();
                scan.reset();
                stored.clear();
            }
            if (!hasBox && !fillRegion.hasBox()) fillRegion = null;
        }
        lockRevision++;
        version++;
        dirty = true;
        return null;
    }

    public void refreshRegion(boolean fill) {
        if (fill && separateRegions()) fillScan.refresh();
        else scan.refresh();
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
        this.fillStored.clear();
        this.fillScan.reset();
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
        root.addProperty("lockRevision", lockRevision);
        if (buildingLock != null) root.add("buildingLock", buildingLock.save());
        if (fillLock != null) root.add("fillLock", fillLock.save());

        JsonArray boxArray = new JsonArray();
        for (int value : this.box) {
            boxArray.add(value);
        }
        root.add("box", boxArray);
        if (separateRegions()) root.add("fillRegion",fillRegion.toJson(false));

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
        if (!claims.isEmpty()) root.add("deliveries", building.save());
        if (!fillClaims.isEmpty()) root.add("fillDeliveries", filling.save());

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

        if (root.has("fillRegion")) {
            // 一个区域数据不完整时保留任务和另一页，不退回共享造成重复统计。
            task.fillRegion = Board.Region.unbound();
            try {
                Board.Region area = Board.Region.read(root.getAsJsonObject("fillRegion"));
                if (volumeOf(area.box()) <= StockpileScanner.MAX_VOLUME && !intersects(task.location(false), area)) {
                    task.fillRegion = area;
                }
            } catch (RuntimeException ignored) {
                // 该页保持未绑定，允许玩家重新框选。
            }
        }

        if (task.hasBox) task.buildingLock = BindingLock.read(root, "buildingLock");
        if (task.hasRegion(true)) task.fillLock = BindingLock.read(root, "fillLock");
        task.lockRevision = root.has("lockRevision") ? root.get("lockRevision").getAsLong() : 0L;

        if (root.has("required") && root.get("required").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("required").entrySet()) {
                int need = entry.getValue().getAsInt();
                if (need > 0) {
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
                if (need > 0) {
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

        task.building.load(root, "deliveries", task.claims);
        task.filling.load(root, "fillDeliveries", task.fillClaims);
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
}
