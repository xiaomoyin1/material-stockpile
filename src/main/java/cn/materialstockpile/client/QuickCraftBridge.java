package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.Board;
import cn.materialstockpile.util.CollectDemand;
import cn.materialstockpile.util.ItemIds;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 和 QuickCraft 的「自动收集投影材料」对接。
 *
 * <p>QuickCraft 的收集器只认 Litematica 的材料 HUD。这里做两件事：
 * <ul>
 *   <li>我们的 HUD 算「可见」时，让 QuickCraft 认为有材料列表（它据此接管右键扫描）；</li>
 *   <li>按仓库缺口补足 MaterialRequest；Litematica 已请求的同种物品只补差额。</li>
 * </ul>
 *
 * <p>全部走反射：QuickCraft 是可选的，本模组编译期不依赖它。
 */
public final class QuickCraftBridge {
    private static final String LISTS_CLASS =
            "com.yiyihehe.quickcraft.litematica.QuickLitematicaMaterialLists";
    private static final String REQUEST_CLASS =
            "com.yiyihehe.quickcraft.QuickMaterialCollector$MaterialRequest";

    private static Constructor<?> requestConstructor;
    private static Method stackGetter;
    private static Method countGetter;
    private static boolean reflectionBroken;
    private static boolean warned;

    // 可见性查询和请求合并共用计划，背包、选页或两个收集开关变化时才重新统计。
    private record Plan(java.lang.ref.WeakReference<Board> source, String player, boolean fill,
                        boolean currentPage, boolean onlyMine, Map<String, Integer> targets) {}
    private static Plan lastPlan;

    private QuickCraftBridge() {
    }

    public static boolean available() {
        try {
            return FabricLoader.getInstance().isModLoaded("quickcraft");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 我们的 HUD 现在算不算「正在显示」——QuickCraft 用它决定要不要接管右键。 */
    public static boolean hudVisible() {
        if (!available() || !ClientConfig.get().hudEnabled) {
            return false;
        }
        Board board = BoardCache.board();
        return board != null && !board.isEmpty() && !targets(board).isEmpty();
    }

    private static Map<String, Integer> targets(Board board) {
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc == null || mc.player == null || !board.id.equals(BoardCache.selectedId())) return Map.of();
        String player = mc.player.getName().getString();
        boolean fill = BoardCache.fillPageSelected();
        ClientConfig config = ClientConfig.get();
        Plan plan = lastPlan;
        if (plan == null || plan.source().get() != board || plan.fill() != fill || !plan.player().equals(player)
                || plan.currentPage() != config.collectCurrentPage || plan.onlyMine() != config.collectOnlyMyClaims) {
            var next = CollectDemand.collectTargets(board, player, fill, config.collectCurrentPage, config.collectOnlyMyClaims);
            lastPlan = plan = new Plan(new java.lang.ref.WeakReference<>(board), player, fill,
                    config.collectCurrentPage, config.collectOnlyMyClaims, next);
        }
        return plan.targets();
    }

    /**
     * 把板子上的缺口补进 QuickCraft 的请求列表。
     *
     * @param requests QuickCraft 的 {@code List<MaterialRequest>}（运行时类型擦除，所以这里拿 Object）
     */
    public static void addMissingRequests(List<Object> requests) {
        if (requests == null || !hudVisible()) {
            return;
        }
        try {
            Board board = BoardCache.board();
            if (board == null || board.isEmpty()) {
                return;
            }
            appendTargets(requests, board, targets(board));
        } catch (Throwable t) {
            warnOnce(t);
        }
    }

    /** 原版收集器会先按物品合并目标、再减背包。只追加未被投影 HUD 覆盖的部分。 */
    static void appendTargets(List<Object> requests, Board board, Map<String, Integer> targets) throws Exception {
        if (targets.isEmpty() || !ensureReflection()) return;
        Map<String, Integer> remaining = new LinkedHashMap<>(targets);
        // collectTargets 已排除背包备齐的目标，保留原始数量供 QuickCraft 扣一次背包。
        for (Object request : requests) {
            if (request == null || !stackGetter.getDeclaringClass().isInstance(request)) continue;
            ItemStack stack = (ItemStack) stackGetter.invoke(request);
            if (stack == null || stack.isEmpty()) continue;
            int existing = Math.max(0, (int) countGetter.invoke(request));
            String key = cn.materialstockpile.util.ItemSignature.keyOf(stack);
            remaining.computeIfPresent(key, (id, count) -> Math.max(0, count - existing));
        }
        for (var entry : remaining.entrySet()) {
            if (entry.getValue() <= 0) continue;
            String key = entry.getKey();
            ItemStack template;
            if (cn.materialstockpile.util.ItemSignature.hasVariant(key)) {
                ItemStack sample = HudFillIcons.icon(board, key);
                if (sample == null || sample.isEmpty()) continue;
                template = sample.copy();
                template.setCount(1);
            } else {
                Item item = ItemIds.item(key);
                if (item == null) continue;
                template = new ItemStack(item);
            }
            requests.add(requestConstructor.newInstance(template, entry.getValue()));
        }
    }

    private static boolean ensureReflection() {
        if (requestConstructor != null && stackGetter != null && countGetter != null) {
            return true;
        }
        if (reflectionBroken) {
            return false;
        }
        try {
            ClassLoader loader = QuickCraftBridge.class.getClassLoader();
            Class<?> requestClass = Class.forName(REQUEST_CLASS, false, loader);
            requestConstructor = requestClass.getConstructor(ItemStack.class, int.class);
            stackGetter = requestClass.getMethod("stack");
            countGetter = requestClass.getMethod("count");
            return true;
        } catch (Throwable t) {
            reflectionBroken = true;
            warnOnce(t);
            return false;
        }
    }

    private static void warnOnce(Throwable t) {
        if (warned) {
            return;
        }
        warned = true;
        MaterialStockpile.LOGGER.warn("[备货板] 与 QuickCraft 的自动收集联动失败（不影响其它功能）", t);
    }

    /** 只有安装并加载了 QuickCraft 时才需要这个类。 */
    public static boolean targetClassPresent() {
        try {
            Class.forName(LISTS_CLASS, false, QuickCraftBridge.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
