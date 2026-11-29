package cn.materialstockpile.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;

/**
 * 统计「投影里的容器要装什么」——也就是容器填充物。
 *
 * <p>建任务时在客户端算一遍（服务端没有原理图），顺便可以留下「装了东西的潜影盒」
 * 的样本 NBT，界面就能画出带内容物的图标。
 *
 * <p>装了东西的潜影盒 / 收纳袋按 {@link ItemSignature 品种键} 分开统计：
 * 装了木头的、装了石头的、空的，是三种不同的需求。
 *
 * <p>规则：
 * <ul>
 *   <li>方块实体里的 {@code Items} 列表（箱子 / 漏斗 / 发射器 / 投掷器 / 熔炉 / 潜影盒…）；</li>
 *   <li>单件物品的方块实体（装饰陶罐 {@code item}、讲台 {@code Book}、唱片机 {@code RecordItem}）；</li>
 *   <li>装了东西的潜影盒 / 收纳袋递归展开（最多 3 层）；</li>
 *   <li>方块实体本身不算物品（新版投影的根标签也带 id 和 components，不能误判）。</li>
 * </ul>
 */
public final class ContainerNeeds {
    /** 潜影盒嵌套深度上限。 */
    public static final int MAX_DEPTH = 3;
    /** NBT 遍历深度上限，防止超深结构卡住。 */
    public static final int MAX_NBT_DEPTH = 10;

    private ContainerNeeds() {
    }

    /** 一个方块实体里的所有内容物。 */
    public static void countBlockEntity(CompoundTag blockEntity, Map<String, Integer> out) {
        countBlockEntity(blockEntity, out, null);
    }

    /**
     * 同上，顺便记下「装了东西的潜影盒 / 收纳袋」的样本 NBT。
     *
     * @param samples 可以为 null（不需要图标时）；键是品种键
     */
    public static void countBlockEntity(CompoundTag blockEntity, Map<String, Integer> out,
                                        Map<String, CompoundTag> samples) {
        if (blockEntity == null || out == null) {
            return;
        }
        walk(blockEntity, out, samples, 0, false);
    }

    /** {@code Items} 列表：每项 {@code {slot, item}}（老格式直接是物品标签）。 */
    public static void countItems(ListTag items, Map<String, Integer> out) {
        countItems(items, out, null);
    }

    public static void countItems(ListTag items, Map<String, Integer> out,
                                  Map<String, CompoundTag> samples) {
        if (items == null || out == null) {
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            Tag element = items.get(i);
            if (element instanceof CompoundTag entry) {
                walk(entry, out, samples, 0, true);
            }
        }
    }

    /** 单个物品标签：本身 + 里面装的东西。 */
    public static void countStack(CompoundTag stack, Map<String, Integer> out, int depth) {
        countStack(stack, out, null, depth);
    }

    public static void countStack(CompoundTag stack, Map<String, Integer> out,
                                  Map<String, CompoundTag> samples, int depth) {
        if (stack == null || out == null) {
            return;
        }
        String id = stack.getStringOr("id", "");
        if (id.isBlank()) {
            return;
        }
        int count = readCount(stack);
        // 有内容物的按品种键分开：装了木头的潜影盒和空潜影盒不是同一行
        String signature = signatureOf(stack);
        String key = signature == null ? id : id + ItemSignature.SEPARATOR + signature;
        if (count > 0) {
            out.merge(key, count, ContainerNeeds::addCapped);
        }
        if (signature != null && samples != null) {
            samples.putIfAbsent(key, stack.copy());
        }
        if (depth >= MAX_DEPTH || !stack.contains("components")) {
            return;
        }
        CompoundTag components = stack.getCompoundOrEmpty("components");

        // 潜影盒 / 箱子这类的容器内容。两种写法都认：
        // 1) 新版：components.{"minecraft:container":[{item:{...}, slot:0}, ...]}，直接是个列表
        // 2) 老版：components.{"minecraft:container":{content:[{slot, item}]}}
        Tag containerTag = components.get("minecraft:container");
        if (containerTag instanceof ListTag containerList) {
            countItems(containerList, out, samples);
        } else if (containerTag instanceof CompoundTag containerCompound) {
            countItems(containerCompound.getListOrEmpty("content"), out, samples);
        }
        // 收纳袋：直接就是一串物品
        ListTag bundle = components.getListOrEmpty("minecraft:bundle_contents");
        for (int i = 0; i < bundle.size(); i++) {
            Tag element = bundle.get(i);
            if (element instanceof CompoundTag inner) {
                countStack(inner, out, samples, depth + 1);
            }
        }
    }

    // ------------------------------------------------------------------
    // 通用遍历
    // ------------------------------------------------------------------

    private static void walk(Tag tag, Map<String, Integer> out, Map<String, CompoundTag> samples,
                             int depth, boolean insideSlots) {
        if (tag == null || depth > MAX_NBT_DEPTH) {
            return;
        }
        if (tag instanceof CompoundTag compound) {
            if (isItemStack(compound, insideSlots)) {
                countStack(compound, out, samples, 0);
                return;
            }
            for (String key : compound.keySet()) {
                walk(compound.get(key), out, samples, depth + 1, insideSlots || isSlotListKey(key));
            }
            return;
        }
        if (tag instanceof ListTag list) {
            for (int i = 0; i < list.size(); i++) {
                Tag element = list.get(i);
                boolean slots = element instanceof CompoundTag entry && entry.contains("slot");
                walk(element, out, samples, depth + 1, insideSlots || slots);
            }
        }
    }

    private static boolean isSlotListKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        return lower.equals("items") || lower.endsWith("_items") || lower.contains("inventory")
                || lower.equals("contents") || lower.equals("content");
    }

    private static boolean isItemStack(CompoundTag tag, boolean insideSlots) {
        String id = tag.getStringOr("id", "");
        if (id.isBlank() || isRegisteredItem(id) == null) {
            return false;
        }
        if (tag.contains("count") || tag.contains("Count")) {
            return true;
        }
        // 槽位列表（Items / inventory…）里的条目一定就是物品；
        // 注意：方块实体的根标签也带 id 和 components（新版格式），不能仅凭 components 认物品，
        // 否则会把「箱子/发射器」这些方块本身当成物品统计。
        if (insideSlots) {
            return true;
        }
        // 不在槽位里时，只有装着东西的潜影盒 / 收纳袋（有容器组件）才说明这是物品
        if (tag.contains("components")) {
            CompoundTag components = tag.getCompoundOrEmpty("components");
            if (components.contains("minecraft:bundle_contents")) {
                return true;
            }
            CompoundTag container = components.getCompoundOrEmpty("minecraft:container");
            return !container.isEmpty();
        }
        return false;
    }

    private static Item isRegisteredItem(String id) {
        try {
            Identifier identifier = Identifier.tryParse(id);
            if (identifier == null) {
                return null;
            }
            return BuiltInRegistries.ITEM.getOptional(identifier).orElse(null);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 品种签名（必须和 ItemSignature 的算法一致）
    // ------------------------------------------------------------------

    private static String signatureOf(CompoundTag stack) {
        if (stack == null || !stack.contains("components")) {
            return null;
        }
        CompoundTag components = stack.getCompoundOrEmpty("components");
        List<String> parts = new ArrayList<>();
        Tag containerTag = components.get("minecraft:container");
        if (containerTag instanceof ListTag list) {
            collectParts(list, parts);
        } else if (containerTag instanceof CompoundTag compound) {
            collectParts(compound.getListOrEmpty("content"), parts);
        }
        collectParts(components.getListOrEmpty("minecraft:bundle_contents"), parts);
        if (parts.isEmpty()) {
            return null;
        }
        parts.sort(String::compareTo);
        return sha1Hex(String.join(";", parts)).substring(0, 8);
    }

    private static void collectParts(ListTag items, List<String> parts) {
        for (int i = 0; i < items.size(); i++) {
            if (!(items.get(i) instanceof CompoundTag entry)) {
                continue;
            }
            CompoundTag child = entry.contains("item") ? entry.getCompoundOrEmpty("item") : entry;
            String childId = child.getStringOr("id", "");
            if (childId.isBlank()) {
                continue;
            }
            String text = childId + "*" + readCount(child);
            String nested = signatureOf(child);
            if (nested != null) {
                text = text + "(" + nested + ")";
            }
            parts.add(text);
        }
    }

    private static String sha1Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (byte value : bytes) {
                builder.append(String.format(Locale.ROOT, "%02x", value));
            }
            return builder.toString();
        } catch (Throwable t) {
            return Integer.toHexString(text.hashCode());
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
