package cn.materialstockpile.client;

import fi.dy.masa.litematica.gui.GuiSchematicBrowserBase;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.GuiTextInputBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.render.GuiContext;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;

/** 统一 MaLiLib 的按钮事件、绘制参数和 Fabric HUD 回调。 */
public final class GuiCompat {
    public static final String BUTTON_LIST = "widgets";

    private GuiCompat() {
    }

    public static void addButton(GuiBase gui, ButtonBase button, Runnable action) {
        gui.addButton(button, (clicked, mouseButton) -> {
            action.run();
            return true;
        });
    }

    public interface Hud extends HudElement {
        void drawHud(GuiGraphicsExtractor graphics);

        @Override
        default void extractRenderState(GuiGraphicsExtractor graphics) {
            drawHud(graphics);
        }
    }

    abstract static class Panel extends GuiBase {
        protected abstract void drawPanel(GuiContext ctx, int x, int y);

        @Override
        protected final void drawContents(GuiContext ctx) {
            drawPanel(ctx, ctx.mouseX(), ctx.mouseY());
        }
    }

    abstract static class Dialog extends GuiTextInputBase {
        Dialog(int maxLength, String title, String initial, Screen parent) {
            super(maxLength, title, initial, parent);
        }

        protected abstract void drawPreview(GuiContext ctx);

        @Override
        public final void drawContents(GuiContext ctx) {
            super.drawContents(ctx);
            drawPreview(ctx);
        }
    }

    abstract static class Browser extends GuiSchematicBrowserBase {
        Browser(int x, int y) {
            super(x, y);
        }

        protected abstract void drawStatus(GuiContext ctx);

        @Override
        public final void drawContents(GuiContext ctx) {
            super.drawContents(ctx);
            drawStatus(ctx);
        }
    }
}
