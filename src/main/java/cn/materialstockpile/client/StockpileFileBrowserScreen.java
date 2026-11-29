package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.gui.GuiSchematicBrowserBase;
import fi.dy.masa.litematica.gui.widgets.WidgetSchematicBrowser;
import fi.dy.masa.litematica.util.FileType;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.widgets.WidgetFileBrowserBase.DirectoryEntry;
import fi.dy.masa.malilib.gui.widgets.WidgetFileBrowserBase.DirectoryEntryType;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.util.StringUtils;
import java.nio.file.Path;
import net.minecraft.client.gui.Font;

/**
 * 从磁盘上挑一个原理图文件建备货任务——**不用先把投影加载进世界**。
 *
 * <p>直接复用 Litematica 自己的文件浏览界面基类（和「加载原理图」是同一个浏览器），
 * 所以目录结构、搜索、双击进目录这些行为都和玩家熟悉的那个界面一致。
 * 选中的文件用 {@code LitematicaSchematic.createFromFile} 读进内存算材料，算完就丢。
 */
public final class StockpileFileBrowserScreen extends GuiSchematicBrowserBase {
    private static final int COLOR_TEXT = 0xFFFFFFFF;
    private static final int COLOR_MUTED = 0xFF9C9C9C;
    private static final int COLOR_BAD = 0xFFFF7070;
    private static final int COLOR_GOOD = 0xFF5FD75F;

    private String status = "";
    private boolean statusIsError;

    public StockpileFileBrowserScreen() {
        super(12, 24);
        this.setTitle(StringUtils.translate("material_stockpile.gui.file_browser.title"));
    }

    @Override
    public String getBrowserContext() {
        return "material_stockpile_files";
    }

    @Override
    public Path getDefaultDirectory() {
        return DataManager.getSchematicsBaseDirectory();
    }

    @Override
    public void initGui() {
        super.initGui();

        int y = this.getScreenHeight() - 26;
        String createLabel = StringUtils.translate("material_stockpile.gui.file_browser.create");
        int width = this.getStringWidth(createLabel) + 20;
        this.addButton(new ButtonGeneric(12, y, width, 20, createLabel),
                (button, mouseButton) -> this.createTaskFromSelection());

        String backLabel = StringUtils.translate("material_stockpile.gui.file_browser.back");
        int backWidth = this.getStringWidth(backLabel) + 20;
        this.addButton(new ButtonGeneric(this.getScreenWidth() - backWidth - 10, y, backWidth, 20, backLabel),
                (button, mouseButton) -> this.closeGui(false));
    }

    /**
     * 选中文件并建任务。
     *
     * <p>注意这里只读文件、只在客户端算材料，不调用任何「加载原理图到世界」的接口，
     * 所以不会在地图上生成投影，也不会进 Litematica 的已加载列表。
     */
    private void createTaskFromSelection() {
        try {
            WidgetSchematicBrowser list = this.getListWidget();
            DirectoryEntry entry = list == null ? null : list.getLastSelectedEntry();
            if (entry == null) {
                this.setStatus("先点一个 .litematic 文件", true);
                return;
            }
            if (entry.getType() != DirectoryEntryType.FILE) {
                this.setStatus("这是文件夹：双击进去，或者选里面的文件", true);
                return;
            }
            if (FileType.fromFile(entry.getFullPath()) != FileType.LITEMATICA_SCHEMATIC) {
                this.setStatus("只支持 .litematic（其它格式先在 Litematica 里转换）", true);
                return;
            }
            this.setStatus("正在读文件算材料…", false);
            LitematicaBridge.Outcome outcome = LitematicaBridge.buildTaskFromFile(entry.getDirectory(), entry.getName());
            if (outcome.failed()) {
                this.setStatus(outcome.message(), true);
                return;
            }
            if (!NetRoute.send(outcome.json())) {
                this.setStatus("没连上服务器，也进不了本地模式", true);
                return;
            }
            this.setStatus("已提交任务：" + cn.materialstockpile.util.FileTaskId.displayName(entry.getName()), false);
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 从文件建任务失败", t);
            this.setStatus("出错了：" + t, true);
        }
    }

    private void setStatus(String message, boolean error) {
        this.status = message == null ? "" : message;
        this.statusIsError = error;
    }

    @Override
    public void drawContents(GuiContext ctx, int mouseX, int mouseY, float partialTicks) {
        super.drawContents(ctx, mouseX, mouseY, partialTicks);
        if (this.status.isEmpty()) {
            return;
        }
        Font font = this.mc.font;
        int y = this.getScreenHeight() - 40;
        int color = this.statusIsError ? COLOR_BAD : COLOR_GOOD;
        ctx.drawString(font, this.status, 12, y, color, false);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}