package cn.materialstockpile.mixin;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.client.MenuLayout;
import cn.materialstockpile.client.StockpileScreen;
import fi.dy.masa.litematica.gui.GuiMainMenu;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.util.StringUtils;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 首帧布局时各模组已添加完按钮，此时可以避开已占用的格子。 */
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
        List<MenuLayout.Slot> occupied = new ArrayList<>(this.buttons.size());
        for (ButtonBase button : this.buttons) {
            occupied.add(new MenuLayout.Slot(button.getX(), button.getY(), button.getWidth(), button.getHeight()));
        }
        MenuLayout.Slot slot = MenuLayout.findSlot(occupied, self.getScreenWidth(), self.getScreenHeight());
        if (slot == null) {
            MaterialStockpile.LOGGER.info("[备货板] 主菜单没有合适的空位，可用快捷键打开（默认 M+Z）");
            return;
        }

        String label = StringUtils.translate("material_stockpile.gui.open_board");
        ButtonGeneric boardButton = new ButtonGeneric(slot.x(), slot.y(), slot.width(), slot.height(), label);
        boardButton.setHoverStrings("material_stockpile.gui.open_board.hover");

        self.addButton(boardButton, (clicked, mouseButton) -> {
            StockpileScreen screen = new StockpileScreen();
            screen.setParent(self);
            GuiBase.openGui(screen);
        });
    }
}
