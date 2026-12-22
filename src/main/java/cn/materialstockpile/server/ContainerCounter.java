package cn.materialstockpile.server;

import cn.materialstockpile.util.ItemIds;
import cn.materialstockpile.util.ItemSignature;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;

/**
 * 把一个容器（箱子 / 木桶 / 漏斗 / 潜影盒…）里的东西数出来的纯函数。
 *
 * <p>规则：
 * <ul>
 *   <li>只看任务里需要的物品（{@code filter}），别的杂物直接跳过，省内存也省报文；</li>
 *   <li>潜影盒 / 收纳袋里的东西也算数——大部分人的材料本来就存在盒子里；</li>
 *   <li>盒子本身也按 1 个计入（如果任务正好需要这个颜色的潜影盒）；</li>
 *   <li>嵌套深度限制 3 层，防止有人做「盒中盒中盒」把服务端拖死。</li>
 * </ul>
 *
 * <p>不依赖任何客户端模组，所以服务端能直接用。
 */
public final class ContainerCounter {
    public static final int MAX_DEPTH = 3;

    private ContainerCounter() {
    }

    public static void countContainer(Container container, Map<String, Integer> out, Set<String> filter) {
        if (container == null || out == null) {
            return;
        }
        int size = container.getContainerSize();
        for (int i = 0; i < size; i++) {
            addStack(container.getItem(i), out, filter, 0);
        }
    }

    /** 单个物品堆叠（含其内部容器内容）计入 out。 */
    public static void addStack(ItemStack stack, Map<String, Integer> out, Set<String> filter, int depth) {
        if (stack == null || stack.isEmpty() || out == null) {
            return;
        }

        String id = ItemIds.of(stack.getItem());
        if (filter == null || filter.contains(id)) {
            out.merge(id, stack.getCount(), Integer::sum);
        }
        ItemContainerContents containerContents = stack.get(DataComponents.CONTAINER);
        BundleContents bundleContents = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (containerContents == null && bundleContents == null) return;
        // 只有容器需要额外识别内容物品种。
        String variant = ItemSignature.keyOf(stack);
        if (ItemSignature.hasVariant(variant)
                && (filter == null || filter.contains(variant))) {
            out.merge(variant, stack.getCount(), Integer::sum);
        }
        if (depth >= MAX_DEPTH) {
            return;
        }

        if (containerContents != null) {
            for (ItemStack inner : containerContents.nonEmptyItemCopyStream().toList()) {
                addStack(inner, out, filter, depth + 1);
            }
        }

        if (bundleContents != null) {
            // items() 在新旧版本都可用（itemCopyStream 在 26.3 被移除了）
            for (net.minecraft.world.item.ItemStackTemplate inner : bundleContents.items()) {
                if (inner == null) {
                    continue;
                }
                String innerId = ItemIds.of(inner.item().value());
                if (filter == null || filter.contains(innerId)) {
                    out.merge(innerId, inner.count(), Integer::sum);
                }
            }
        }
    }
}
