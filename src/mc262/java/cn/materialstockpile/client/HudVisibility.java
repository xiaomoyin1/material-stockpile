package cn.materialstockpile.client;

import net.minecraft.client.Minecraft;

/** 检查玩家是否按 F1 隐藏了 HUD。 */
final class HudVisibility {
    private HudVisibility() {
    }

    static boolean hasScreen(Minecraft minecraft) {
        return minecraft.gui.screen() != null;
    }

    static boolean isHidden(Minecraft minecraft) {
        return minecraft.gui != null && minecraft.gui.hud != null && minecraft.gui.hud.isHidden();
    }
}
