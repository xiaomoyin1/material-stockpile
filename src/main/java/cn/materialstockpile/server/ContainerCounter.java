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
    public static final int MAX_DEPTH = ItemSignature.MAX_DEPTH;

    private static int sum(int a, int b) {
        return (int) Math.min(Integer.MAX_VALUE, (long) a + b);
    }

    /** 每次切换任务或认领范围时构建一次。只有需要区分盒体时才计算内容签名。 */
    public static final class Filter {
        private final Set<String> tracked;
        private final Set<String> exact;
        private final Set<String> variants = new java.util.HashSet<>();

        public Filter(Set<String> tracked, Set<String> exact) {
            this.tracked = tracked;
            this.exact = exact;
            if (tracked == null) return;
            for (String key : tracked) {
                if (ItemSignature.hasVariant(key)) variants.add(ItemSignature.baseId(key));
                else if (exact.contains(key)) variants.add(key);
            }
            // 自己只认领普通盒，但别人的填充清单要求特定内容时也要区分。
            for (String key : exact) {
                if (ItemSignature.hasVariant(key)) {
                    String base = ItemSignature.baseId(key);
                    if (tracked.contains(base)) variants.add(base);
                }
            }
        }

        public boolean needsSignature(String id) {
            return tracked == null || variants.contains(id);
        }
    }

    private ContainerCounter() {
    }

    public static void countContainer(Container container, Map<String, Integer> out, Set<String> filter) {
        countContainer(container, out, filter, Set.of());
    }

    /** 对填充物严格区分空盒和带内容的盒。同一盒子只能贡献一次本体。 */
    public static void countContainer(Container container, Map<String, Integer> out, Set<String> filter,
                                      Set<String> exact) {
        countMatching(container, out, new Filter(filter, exact));
    }

    public static void countMatching(Container container, Map<String, Integer> out, Filter match) {
        if (container == null || out == null) {
            return;
        }
        int size = container.getContainerSize();
        for (int i = 0; i < size; i++) {
            addStack(container.getItem(i), out, match, 0);
        }
    }

    /** 单个物品堆叠（含其内部容器内容）计入 out。 */
    public static void addStack(ItemStack stack, Map<String, Integer> out, Set<String> filter, int depth) {
        addStack(stack, out, new Filter(filter, Set.of()), depth);
    }

    private static void addStack(ItemStack stack, Map<String, Integer> out, Filter match, int depth) {
        Set<String> filter = match.tracked;
        Set<String> exact = match.exact;
        if (stack == null || stack.isEmpty() || out == null) {
            return;
        }

        String id = ItemIds.of(stack.getItem());
        ItemContainerContents containerContents = stack.get(DataComponents.CONTAINER);
        BundleContents bundleContents = stack.get(DataComponents.BUNDLE_CONTENTS);
        boolean mayContain = containerContents != null || bundleContents != null;
        String variant = mayContain && match.needsSignature(id) ? ItemSignature.keyOf(stack) : id;
        boolean packed = ItemSignature.hasVariant(variant);
        if (packed && (filter == null || filter.contains(variant))) {
            out.merge(variant, stack.getCount(), ContainerCounter::sum);
        }
        if ((!packed || (!exact.contains(id) && !exact.contains(variant)
                && (filter == null || !filter.contains(variant))))
                && (filter == null || filter.contains(id))) {
            out.merge(id, stack.getCount(), ContainerCounter::sum);
        }
        if (!mayContain) return;
        if (depth >= MAX_DEPTH) {
            return;
        }

        if (containerContents != null) {
            for (ItemStack inner : containerContents.nonEmptyItemCopyStream().toList()) {
                addStack(inner, out, match, depth + 1);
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
                    out.merge(innerId, inner.count(), ContainerCounter::sum);
                }
            }
        }
    }
}
