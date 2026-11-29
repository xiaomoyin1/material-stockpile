package cn.materialstockpile.client;

import net.fabricmc.loader.api.FabricLoader;

/**
 * 「某个前置在不在」的判断全部收在这里。
 *
 * <p>为什么不直接写在用它的类里：Java 在加载一个类时可能去解析它引用的类型，
 * 如果 {@link LitematicaBridge} 自己检查「Litematica 在不在」，缺少前置时
 * 反而会先因为找不到 Litematica 的类而炸掉。所以判断必须放在一个
 * <b>不引用任何前置类型</b> 的小类里。
 */
public final class ModPresence {
    private ModPresence() {
    }

    /** 能不能从投影里取材料 / 读选区（需要 Litematica + MaLiLib）。 */
    public static boolean litematica() {
        return loaded("litematica") && loaded("malilib");
    }

    /** HUD 能不能画（需要 Fabric 的 HUD 钩子 + MaLiLib 的 GuiContext）。 */
    public static boolean hud() {
        return loaded("fabric-rendering-v1") && loaded("malilib");
    }

    public static boolean malilib() {
        return loaded("malilib");
    }

    private static boolean loaded(String modId) {
        try {
            return FabricLoader.getInstance().isModLoaded(modId);
        } catch (Throwable t) {
            return false;
        }
    }
}
