package cn.materialstockpile.util;

import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

/**
 * 统计「投影里的容器要装什么」——也就是容器填充物。
 *
 * <p>投影的方块实体 NBT 里带着箱子/潜影盒的内容物，Litematica 的材料列表只算方块、不算这些，
 * 所以备货的时候经常漏掉「要塞进箱子里的东西」。这里把它们的数量加进需求里。
 *
 * <p>规则：
 * <ul>
 *   <li>{@code Items} 里每一项读 {@code item} 子标签（1.20.5+ 的格式），老格式直接读自己；</li>
 *   <li>潜影盒 / 收纳袋里的东西也递归算（{@code minecraft:container} / {@code minecraft:bundle_contents}）；</li>
 *   <li>最多 3 层，防止盒中盒把内存吃光；</li>
 *   <li>只做 NBT 读取，不依赖注册表，离线可测。</li>
 * </ul>
 */
public final class ContainerNeeds {
    public static final int MAX_DEPTH = 3;

    private ContainerNeeds() {
    }

    /** 一个方块实体的 NBT（箱子 / 木桶 / 漏斗 / 潜影盒…）里的内容物。 */
    public static void countBlockEntity(CompoundTag blockEntity, Map<String, Integer> out) {
        if (blockEntity == null || out == null) {
            return;
        }
        countItems(blockEntity.getListOrEmpty("Items"), out);
    }

    /** {@code Items} 列表：每项 {@code {slot, item}}，item 才是真正的物品标签。 */
    public static void countItems(ListTag items, Map<String, Integer> out) {
        if (items == null || out == null) {
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            Tag element = items.get(i);
            if (!(element instanceof CompoundTag entry)) {
                continue;
            }
            CompoundTag stack = entry.contains("item") ? entry.getCompoundOrEmpty("item") : entry;
            countStack(stack, out, 0);
        }
    }

    /** 单个物品标签：本身 + 里面装的东西。 */
    public static void countStack(CompoundTag stack, Map<String, Integer> out, int depth) {
        if (stack == null || out == null) {
            return;
        }
        String id = stack.getStringOr("id", "");
        if (id.isBlank()) {
            return;
        }
        int count = readCount(stack);
        if (count > 0) {
            out.merge(id, count, ContainerNeeds::addCapped);
        }
        if (depth >= MAX_DEPTH || !stack.contains("components")) {
            return;
        }
        CompoundTag components = stack.getCompoundOrEmpty("components");

        // 潜影盒 / 箱子这类的容器内容：{content:[{slot, item}]}
        CompoundTag container = components.getCompoundOrEmpty("minecraft:container");
        if (!container.isEmpty()) {
            countItems(container.getListOrEmpty("content"), out);
        }

        // 收纳袋：直接就是一串物品
        ListTag bundle = components.getListOrEmpty("minecraft:bundle_contents");
        for (int i = 0; i < bundle.size(); i++) {
            Tag element = bundle.get(i);
            if (element instanceof CompoundTag inner) {
                countStack(inner, out, depth + 1);
            }
        }
    }

    private static int readCount(CompoundTag stack) {
        if (stack.contains("count")) {
            return Math.max(0, stack.getIntOr("count", 0));
        }
        // 1.20.4 及更早：Count 是 byte
        return Math.max(0, stack.getIntOr("Count", 1));
    }

    private static int addCapped(int a, int b) {
        return (int) Math.min(Integer.MAX_VALUE, (long) a + b);
    }
}
