package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.net.ClientOps;
import cn.materialstockpile.server.TaskData;
import cn.materialstockpile.util.ItemIds;
import fi.dy.masa.malilib.gui.GuiTextInputBase;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.util.StringUtils;
import java.util.List;

/** 在 MaLiLib 数字输入对话框内预览两张清单，确认后仅发送任务 ID 和绝对倍数。 */
public final class MultiplierScreen extends GuiTextInputBase {
    private final String taskId;
    private final int original;
    private Board preview;
    private int factor;
    private String error = "";
    private String blockLine = "";
    private String fillLine = "";

    public MultiplierScreen(StockpileScreen parent, Board board) {
        super(24, "material_stockpile.gui.multiplier_title", Integer.toString(board.multiplier), parent);
        this.taskId = board.id;
        this.original = board.multiplier;
        setWidthAndHeight(this.dialogWidth, 122);
        centerOnScreen();
        this.textField.setY(this.dialogTop + 20);
        this.textField.moveCursorToEnd(false);
        this.textField.setHighlightPos(0);
    }

    private void updatePreview(String value) {
        Board board = BoardCache.board();
        int n = ClientOps.parseMultiplier(value);
        if (this.preview == board && this.factor == n) return;
        this.preview = board;
        this.factor = n;
        this.error = "";
        this.fillLine = "";
        if (!this.taskId.equals(board.id) || board.multiplier != this.original || board.isEmpty()) {
            this.error = StringUtils.translate("material_stockpile.gui.multiplier_changed");
            return;
        }
        int max = TaskData.MAX_NEED;
        int min = 1;
        for (var list : List.of(board.rows, board.fillRows)) {
            for (Board.Row row : list) {
                int unit = row.need() / this.original;
                if (unit <= 0) continue;
                max = Math.min(max, TaskData.MAX_NEED / unit);
                min = Math.max(min, Math.ceilDiv(row.claimTotal(), unit));
            }
        }
        if (n < min || n > max) {
            this.error = StringUtils.translate("material_stockpile.gui.multiplier_range", min, max);
            this.fillLine = min > 1 ? StringUtils.translate("material_stockpile.gui.multiplier_claims") : "";
            return;
        }
        this.blockLine = StringUtils.translate("material_stockpile.gui.multiplier_blocks",
                ItemIds.count(board.totalNeed() / this.original * n));
        this.fillLine = StringUtils.translate("material_stockpile.gui.multiplier_fill",
                ItemIds.count(board.fillTotalNeed() / this.original * n));
    }

    @Override
    protected boolean applyValue(String value) {
        updatePreview(value);
        if (!this.error.isEmpty()) return false;
        if (!NetRoute.send(ClientOps.multiplier(this.taskId, this.factor))) {
            this.fillLine = "";
            this.error = StringUtils.translate("material_stockpile.gui.multiplier_offline");
            return false;
        }
        return true;
    }

    @Override
    public void drawContents(GuiContext ctx, int mouseX, int mouseY, float partialTicks) {
        super.drawContents(ctx, mouseX, mouseY, partialTicks);
        updatePreview(this.textField.getValue());
        int left = this.dialogLeft + 12;
        int y = this.dialogTop + 77;
        String name = "×" + this.original + "  " + this.preview.name;
        ctx.drawString(this.font, this.font.plainSubstrByWidth(name, this.dialogWidth - 24),
                left, y, 0xFFFFD479, false);
        if (!this.error.isEmpty()) {
            ctx.drawString(this.font, this.error, left, y + 13, 0xFFFF8888, false);
            ctx.drawString(this.font, this.fillLine, left, y + 26, 0xFFBFDAD5, false);
        } else {
            ctx.drawString(this.font, this.blockLine, left, y + 13, 0xFFFFFFFF, false);
            ctx.drawString(this.font, this.fillLine, left, y + 26, 0xFFBFDAD5, false);
        }
    }
}
