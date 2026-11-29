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

/**
 * HUD 用的填充物图标：把服务端下发的样本 NBT（SNBT）还原成真实物品栈，
 * 这样装了木头的潜影盒就能画出「带木头」的图标。
 *
 * <p>HUD 每帧都画，所以解析结果按「任务 + 样本表」缓存一次。
 */
final class HudFillIcons {
    private static String cachedKey = "";
    private static Map<String, ItemStack> cachedIcons = Map.of();
    private static Map<String, String> cachedLabels = Map.of();

    private HudFillIcons() {
    }

    /** 某个品种键的图标；没有样本返回 null。 */
    static ItemStack icon(Board board, String itemId) {
        if (board == null || !cn.materialstockpile.util.ItemSignature.hasVariant(itemId)) {
            return null;
        }
        ensure(board);
        return cachedIcons.get(itemId);
    }

    /** 品种键的显示名：基础名 +（内容物）。 */
    static String label(Board board, String itemId) {
        String base = ItemIds.displayName(cn.materialstockpile.util.ItemSignature.baseId(itemId));
        if (board == null || !cn.materialstockpile.util.ItemSignature.hasVariant(itemId)) {
            return base;
        }
        ensure(board);
        String suffix = cachedLabels.get(itemId);
        return suffix == null || suffix.isEmpty() ? base : base + "（" + suffix + "）";
    }

    private static void ensure(Board board) {
        String key = (board.id == null ? "" : board.id) + "|" + board.fillSamples.hashCode();
        if (key.equals(cachedKey)) {
            return;
        }
        cachedKey = key;
        Map<String, ItemStack> icons = new HashMap<>();
        Map<String, String> labels = new HashMap<>();
        if (!board.fillSamples.isEmpty()) {
            net.minecraft.core.RegistryAccess registries = null;
            try {
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                if (mc.level != null) {
                    registries = mc.level.registryAccess();
                }
            } catch (Throwable ignored) {
                // 没世界就画普通图标
            }
            if (registries != null) {
                DynamicOps<net.minecraft.nbt.Tag> ops =
                        net.minecraft.resources.RegistryOps.create(NbtOps.INSTANCE, registries);
                for (Map.Entry<String, String> entry : board.fillSamples.entrySet()) {
                    try {
                        CompoundTag tag = TagParser.parseCompoundFully(entry.getValue());
                        ItemStack stack = ItemStack.CODEC.parse(ops, tag).result().orElse(ItemStack.EMPTY);
                        if (stack.isEmpty()) {
                            continue;
                        }
                        icons.put(entry.getKey(), stack);
                        String suffix = firstContentName(stack);
                        if (!suffix.isEmpty()) {
                            labels.put(entry.getKey(), suffix);
                        }
                    } catch (Throwable ignored) {
                        // 坏样本丢掉
                    }
                }
            }
        }
        cachedIcons = icons;
        cachedLabels = labels;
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
