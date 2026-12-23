package cn.materialstockpile.util;

import java.util.Locale;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * 物品 id 的两端互转 + 显示辅助。
 *
 * <p>备货板全程只传字符串 id（例如 {@code minecraft:stone}），不传 NBT / 组件，
 * 这样服务端不需要加载任何客户端模组的类，人多的时候报文也小。
 */
public final class ItemIds {
    private ItemIds() {
    }

    /** 物品 -> 命名空间 id。取不到时退回 minecraft:air。 */
    public static String of(Item item) {
        if (item == null || item == Items.AIR) {
            return "minecraft:air";
        }
        Identifier id = BuiltInRegistries.ITEM.getKey(item);
        return id == null ? "minecraft:air" : id.toString();
    }

    /** 字符串 id -> 物品；未知 id 返回 null（注意 ITEM 是带默认值的注册表，直接 get 会拿到 air）。 */
    public static Item item(String id) {
        id = ItemSignature.baseId(id);
        if (id == null || id.isBlank()) {
            return null;
        }
        try {
            Identifier rl = Identifier.tryParse(id);
            if (rl == null) {
                return null;
            }
            Item item = BuiltInRegistries.ITEM.getValue(rl);
            if (item == null || item == Items.AIR) {
                return "minecraft:air".equals(id) ? Items.AIR : null;
            }
            return item;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 客户端显示名；取不到就退回原始 id。 */
    public static String displayName(String id) {
        try {
            Item item = item(id);
            if (item == null) {
                return id;
            }
            return new ItemStack(item).getHoverName().getString();
        } catch (Throwable t) {
            return id;
        }
    }

    /** 1,234,567 这种带千分位的数字。 */
    public static String count(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    public static String formatPercent(double progress) {
        if (progress >= 1) return "100%";
        if (!(progress > 0)) return "0%";
        long tenths = Math.min(999, Math.round(progress * 1000));
        if (tenths == 0) return "<0.1%";
        return tenths % 10 == 0 ? (tenths / 10) + "%" : (tenths / 10) + "." + (tenths % 10) + "%";
    }
}
