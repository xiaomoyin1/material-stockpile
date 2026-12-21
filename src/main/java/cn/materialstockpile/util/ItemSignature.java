package cn.materialstockpile.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;

/**
 * 物品的「品种键」：同一种物品但内容物不同，算不同的品种。
 *
 * <p>例：装了木头的潜影盒 {@code minecraft:shulker_box#a1b2c3d4}、
 * 装了石头的潜影盒 {@code minecraft:shulker_box#99887766}、空潜影盒就是 {@code minecraft:shulker_box}。
 *
 * <p>签名只取「内容物的 id + 数量」（排序后取 SHA-1 前 8 位），够区分品种，也不会让报文变长。
 * 服务端只需要把它当普通字符串存，认领 / 忽略 / 缺口都按这个键走。
 */
public final class ItemSignature {
    /** 品种键的分隔符。 */
    public static final char SEPARATOR = '#';
    /** 最多看几层「盒中盒」。 */
    private static final int MAX_DEPTH = 2;

    private ItemSignature() {
    }

    /** 品种键对应的基础物品 id。 */
    public static String baseId(String key) {
        if (key == null) {
            return "";
        }
        int index = key.indexOf(SEPARATOR);
        return index < 0 ? key : key.substring(0, index);
    }

    /** 这个键是不是带内容物的品种。 */
    public static boolean hasVariant(String key) {
        return key != null && key.indexOf(SEPARATOR) >= 0;
    }

    /**
     * 物品栈的品种键：有内容物就带签名，没内容就是普通 id。
     */
    public static String keyOf(ItemStack stack) {
        String base = ItemIds.of(stack == null ? null : stack.getItem());
        String signature = signatureOf(stack);
        return signature == null ? base : base + SEPARATOR + signature;
    }

    /** 内容物签名；没有内容（或空盒子）返回 null。 */
    public static String signatureOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        try {
            List<String> parts = new ArrayList<>();
            ItemContainerContents container = stack.get(DataComponents.CONTAINER);
            if (container != null) {
                for (ItemStack inner : container.nonEmptyItemCopyStream().toList()) {
                    parts.add(describe(inner, 1));
                }
            }
            BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
            if (bundle != null) {
                for (net.minecraft.world.item.ItemStackTemplate inner : bundle.items()) {
                    if (inner == null) {
                        continue;
                    }
                    parts.add(ItemIds.of(inner.item().value()) + "*" + inner.count());
                }
            }
            if (parts.isEmpty()) {
                return null;
            }
            parts.sort(String::compareTo);
            return sha1Hex(String.join(";", parts)).substring(0, 8);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String describe(ItemStack stack, int depth) {
        String base = ItemIds.of(stack.getItem());
        String text = base + "*" + stack.getCount();
        if (depth < MAX_DEPTH) {
            String inner = signatureOf(stack);
            if (inner != null) {
                text = text + "(" + inner + ")";
            }
        }
        return text;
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
}