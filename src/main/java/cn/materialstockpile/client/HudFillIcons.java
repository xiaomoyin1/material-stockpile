package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.util.ItemIds;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.TagParser;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import com.mojang.serialization.DynamicOps;

/** 备货板与 HUD 共用的样本缓存。仅解析实际显示的品种，库存更新不重复解析同一份样本。 */
final class HudFillIcons {
    private record Sample(String source, ItemStack stack, String suffix) {}

    private static final Map<String, Sample> cache = new HashMap<>();
    private static String task;
    private static net.minecraft.core.RegistryAccess registries;
    private static Map<String, String> sources;

    private HudFillIcons() {
    }

    static void clear() {
        cache.clear();
        task = null;
        registries = null;
        sources = null;
    }

    static ItemStack icon(Board board, String itemId) {
        Sample sample = sample(board, itemId);
        return sample == null ? null : sample.stack();
    }

    static String label(Board board, String itemId) {
        String base = ItemIds.displayName(cn.materialstockpile.util.ItemSignature.baseId(itemId));
        Sample sample = sample(board, itemId);
        return sample == null || sample.suffix().isEmpty() ? base : base + "（" + sample.suffix() + "）";
    }

    private static Sample sample(Board board, String itemId) {
        if (board == null || !cn.materialstockpile.util.ItemSignature.hasVariant(itemId)) return null;
        String source = board.fillSamples.get(itemId);
        if (source == null || source.isEmpty()) return null;
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc == null || mc.level == null) return null;
        var current = mc.level.registryAccess();
        if (registries != current || !java.util.Objects.equals(task, board.id)) {
            clear();
            registries = current;
            task = board.id;
        }
        if (sources != board.fillSamples) {
            sources = board.fillSamples;
            cache.keySet().retainAll(sources.keySet());
        }
        Sample cached = cache.get(itemId);
        if (cached != null && source.equals(cached.source())) return cached;
        Sample parsed = parse(source);
        cache.put(itemId, parsed);
        return parsed;
    }

    private static Sample parse(String source) {
        try {
            DynamicOps<net.minecraft.nbt.Tag> ops =
                    net.minecraft.resources.RegistryOps.create(NbtOps.INSTANCE, registries);
            CompoundTag tag = TagParser.parseCompoundFully(source);
            ItemStack stack = ItemStack.CODEC.parse(ops, tag).result().orElse(ItemStack.EMPTY);
            if (!stack.isEmpty()) return new Sample(source, stack, firstContentName(stack));
        } catch (Exception ignored) {
            // 缓存失败结果，避免每帧反复解析同一个损坏的样本。
        }
        return new Sample(source, null, "");
    }

    /** 样本里第一件内容物的名字（给「潜影盒（木头）」用）。 */
    private static String firstContentName(ItemStack stack) {
        try {
            ItemContainerContents contents = stack.get(DataComponents.CONTAINER);
            if (contents == null) {
                return "";
            }
            for (net.minecraft.world.item.ItemStackTemplate template : contents.nonEmptyItems()) {
                if (template == null) {
                    continue;
                }
                return ItemIds.displayName(net.minecraft.core.registries.BuiltInRegistries.ITEM
                        .getKey(template.item().value()).toString());
            }
        } catch (Throwable ignored) {
            // 拿不到就算了
        }
        return "";
    }
}
