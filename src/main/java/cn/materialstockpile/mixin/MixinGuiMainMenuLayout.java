package cn.materialstockpile.mixin;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.client.MenuLayout;
import cn.materialstockpile.client.StockpileScreen;
import fi.dy.masa.litematica.gui.GuiMainMenu;
import fi.dy.masa.litematica.selection.SelectionMode;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.util.StringUtils;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在 Litematica 主菜单的「配置菜单」（第 2 列）和「Syncmatics 菜单」（第 3 列）之间，
 * 插一列「备货板」，并把原来的第 3 列整体右移一格。
 *
 * <p>为什么不在 {@code initGui} 里做：主菜单的按钮由 Litematica 和其它模组（Syncmatica）
 * 各自在 initGui 里加，谁先谁后取决于 Mixin 的合并顺序，靠不住。
 * 这里改成<b>首帧渲染时补一次</b>——那时所有模组的按钮都已经就位，
 * 我们能确定地把 x 大于等于第 3 列的那些按钮右移，再把我们的按钮放进空出来的位置。
 *
 * <p>由于目标类选的是 {@link GuiBase}（{@code initGui}/{@code extractRenderState} 都定义在这里），
 * 注入时用 {@code instanceof GuiMainMenu} 精确限定只对主菜单生效。
 */
@Mixin(GuiBase.class)
public abstract class MixinGuiMainMenuLayout {
    @Shadow
    @Final
    private List<ButtonBase> buttons;

    @Unique
    private boolean materialstockpile$layoutDone;

    /** 每次 initGui（打开界面、改窗口大小）都重新布局一次。 */
    @Inject(method = "initGui", at = @At("HEAD"))
    private void materialstockpile$resetLayout(CallbackInfo callbackInfo) {
        this.materialstockpile$layoutDone = false;
    }

    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void materialstockpile$ensureButton(GuiGraphicsExtractor graphics, int mouseX, int mouseY,
                                               float partialTicks, CallbackInfo callbackInfo) {
        if (this.materialstockpile$layoutDone) {
            return;
        }
        if (!(((Object) this) instanceof GuiMainMenu)) {
            return;
        }
        this.materialstockpile$layoutDone = true;
        try {
            this.materialstockpile$insertButton();
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 往 Litematica 主菜单插按钮失败", t);
        }
    }

    @Unique
    private void materialstockpile$insertButton() {
        GuiBase self = (GuiBase) (Object) this;
        int width = MenuLayout.sanitizeButtonWidth(this.materialstockpile$buttonWidth(self));
        int slotX = MenuLayout.syncColumnX(width);
        int shift = MenuLayout.shiftAmount(width);

        if (MenuLayout.requiredRightEdge(width) > self.getScreenWidth() - 8) {
            MaterialStockpile.LOGGER.info("[备货板] 窗口太窄，主菜单里不放按钮（可按 F9 打开）");
            return;
        }

        // 把第 3 列（Syncmatica 的按钮）以及更靠右的按钮整体右移一格
        for (ButtonBase button : this.buttons) {
            if (button.getX() >= slotX - 2 && button.getY() <= 100) {
                button.setX(button.getX() + shift);
            }
        }

        String label = StringUtils.translate("material_stockpile.gui.open_board");
        ButtonGeneric boardButton = new ButtonGeneric(slotX, MenuLayout.BUTTON_Y, width, 20, label);
        boardButton.setHoverStrings("material_stockpile.gui.open_board.hover");

        self.addButton(boardButton, (clicked, mouseButton) -> {
            StockpileScreen screen = new StockpileScreen();
            screen.setParent(self);
            GuiBase.openGui(screen);
        });
    }

    /** 复刻 {@code GuiMainMenu.getButtonWidth()}（原方法 private），只用公开 API。 */
    @Unique
    private int materialstockpile$buttonWidth(GuiBase gui) {
        int width = 0;
        for (GuiMainMenu.ButtonListenerChangeMenu.ButtonType type
                : GuiMainMenu.ButtonListenerChangeMenu.ButtonType.values()) {
            width = Math.max(width, gui.getStringWidth(type.getDisplayName()) + 30);
        }
        for (SelectionMode mode : SelectionMode.values()) {
            String label = StringUtils.translate("litematica.gui.button.area_selection_mode", mode.getDisplayName());
            width = Math.max(width, gui.getStringWidth(label) + 10);
        }
        return width;
    }
}
