package cn.materialstockpile.mixin;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.client.GuiCompat;
import cn.materialstockpile.client.StockpileScreen;
import fi.dy.masa.litematica.gui.GuiPlacementConfiguration;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.util.StringUtils;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 把「备货板」按钮塞进 Litematica 的投影配置菜单（右上角那一列的最下面 / 右侧）。
 *
 * <p>注入点是 {@code GuiPlacementConfiguration.initGui()} 的 RETURN：
 * Litematica 自己先把菜单排好，我们再补一个按钮，不去动它的布局代码。
 * 这个界面的右侧列从 y=22 一直排到 y≈323，所以按钮放在屏幕右下角，
 * 既不会盖住右侧那排开关，也仍然是「投影配置菜单的右边」。
 *
 * <p>点进来时会带着这份投影的 hashId，备货板会直接切到它对应的任务。
 */
@Mixin(GuiPlacementConfiguration.class)
public abstract class MixinGuiPlacementConfiguration extends GuiBase {
    private static final int STOCKPILE_BUTTON_MARGIN = 10;
    private static final int STOCKPILE_BUTTON_BOTTOM_MARGIN = 28;

    @Inject(method = "initGui", at = @At("RETURN"))
    private void materialstockpile$addBoardButton(CallbackInfo callbackInfo) {
        try {
            int screenWidth = this.getScreenWidth();
            int screenHeight = this.getScreenHeight();
            String label = StringUtils.translate("material_stockpile.gui.open_board");
            int width = Math.max(90, this.getStringWidth(label) + 30);
            int x = screenWidth - width - STOCKPILE_BUTTON_MARGIN;
            int y = screenHeight - STOCKPILE_BUTTON_BOTTOM_MARGIN;

            // 这个界面右侧那一列会一直排到 y≈323（高版式），下面才是空的。
            // 屏幕太矮时宁可不加按钮，也不要盖住 Litematica 自己的控件——F9 仍然能打开。
            if (screenHeight < 328) {
                // 窄版式：底部那排按钮从左边排起，右边还空着
                if (x < 280) {
                    MaterialStockpile.LOGGER.info("[备货板] 窗口太窄，投影配置菜单里不放按钮（可按 F9 打开）");
                    return;
                }
            } else if (y < 330) {
                MaterialStockpile.LOGGER.info("[备货板] 窗口太矮，投影配置菜单里不放按钮（可按 F9 打开）");
                return;
            }

            ButtonGeneric button = new ButtonGeneric(x, y, width, 20, label);
            button.setHoverStrings("material_stockpile.gui.open_board.hover");

            GuiPlacementConfiguration self = (GuiPlacementConfiguration) (Object) this;
            GuiCompat.addButton(this, button, () -> {
                String taskId = self.placement == null || self.placement.getHashId() == null
                        ? ""
                        : self.placement.getHashId().toString();
                StockpileScreen screen = new StockpileScreen(taskId, self.placement);
                screen.setParent(this);
                GuiBase.openGui(screen);
            });
        } catch (Throwable t) {
            // 界面里加个按钮失败不该影响游戏，最多是没这个入口
            MaterialStockpile.LOGGER.warn("[备货板] 往 Litematica 投影配置菜单加按钮失败", t);
        }
    }
}
