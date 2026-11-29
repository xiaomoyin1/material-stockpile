package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.Board;
import cn.materialstockpile.util.CollectDemand;
import cn.materialstockpile.util.ItemIds;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 和 QuickCraft 的「自动收集投影材料」对接。
 *
 * <p>QuickCraft 的收集器只认 Litematica 的材料 HUD。这里做两件事：
 * <ul>
 *   <li>我们的 HUD 算「可见」时，让 QuickCraft 认为有材料列表（它据此接管右键扫描）；</li>
 *   <li>把板子上的缺口补进它的 MaterialRequest 列表（同一种物品它已经有了就跳过，不和 Litematica 重复）。</li>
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
    private static boolean reflectionBroken;
    private static boolean warned;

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
        return board != null && !board.isEmpty() && CollectDemand.hasDemand(board.rows);
    }

    /**
     * 把板子上的缺口补进 QuickCraft 的请求列表。
     *
     * @param requests QuickCraft 的 {@code List<MaterialRequest>}（运行时类型擦除，所以这里拿 Object）
     */
    public static void addMissingRequests(List<Object> requests) {
        if (requests == null || !available()) {
            return;
        }
        try {
            Board board = BoardCache.board();
            if (board == null || board.isEmpty()) {
                return;
            }
            Map<String, Integer> missing = CollectDemand.missingByItem(board.rows);
            if (missing.isEmpty()) {
                return;
            }
            if (!ensureReflection()) {
                return;
            }

            Set<String> present = new HashSet<>();
            for (Object request : requests) {
                String id = itemIdOf(request);
                if (id != null) {
                    present.add(id);
                }
            }

            for (Map.Entry<String, Integer> entry : missing.entrySet()) {
                if (present.contains(entry.getKey())) {
                    continue;
                }
                Item item = ItemIds.item(entry.getKey());
                if (item == null) {
                    continue;
                }
                requests.add(newRequest(new ItemStack(item), entry.getValue()));
            }
        } catch (Throwable t) {
            warnOnce(t);
        }
    }

    private static Object newRequest(ItemStack stack, int count) throws Exception {
        return requestConstructor.newInstance(stack, count);
    }

    private static String itemIdOf(Object request) {
        try {
            Object value = stackGetter.invoke(request);
            if (!(value instanceof ItemStack stack) || stack.isEmpty()) {
                return null;
            }
            return ItemIds.of(stack.getItem());
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean ensureReflection() {
        if (requestConstructor != null && stackGetter != null) {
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
