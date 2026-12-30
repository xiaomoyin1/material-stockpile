package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.util.ClaimText;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.render.GuiContext;
import java.util.List;
import java.util.TreeMap;

/** 统计的是已核实的交付；背包内容不属于贡献。按快照及页面缓存，绘制时只访问当前页。 */
public final class ContributionScreen extends GuiCompat.Panel {
    public record Totals(String name, long claimed, long delivered) {
        public long remaining() { return claimed - delivered; }
    }

    private final StockpileScreen parentScreen;
    private final String task;
    private int tab, page;
    private Board cached;
    private List<Totals> players = List.of();

    ContributionScreen(StockpileScreen parent, String task, boolean fill) {
        this.parentScreen = parent;
        this.task = task;
        this.tab = fill ? 1 : 0;
        this.setParent(parent);
        this.setTitle(fi.dy.masa.malilib.util.StringUtils.translate("material_stockpile.gui.contributions_title"));
    }

    public static List<Totals> summarize(Board b, int tab) {
        var tally = new TreeMap<String, Totals>();
        for (int i = 0; i < 2; i++) {
            if (tab != 2 && i != tab) continue;
            for (var row : i == 1 ? b.fillRows : b.rows) {
                if (i == 1 ? b.isFillIgnored(row.id()) : b.isIgnored(row.id())) continue;
                for (var c : row.claims()) {
                    tally.compute(c.player(), (key, old) -> new Totals(key,
                            (old == null ? 0 : old.claimed()) + c.amount(),
                            (old == null ? 0 : old.delivered()) + c.delivered()));
                }
            }
        }
        return List.copyOf(tally.values());
    }

    private int tableWidth() { return Math.min(470, getScreenWidth() - 16); }
    private int startX() { return (getScreenWidth() - tableWidth()) / 2; }
    private int pageSize() { return Math.max(1, (getScreenHeight() - 135) / 17); }
    private int lastPage() { return Math.max(0, (players.size() - 1) / pageSize()); }
    private void turn(int delta) { page = Math.clamp(page + delta, 0, lastPage()); }
    private String titleFor(int i) { return i == 0 ? "建筑材料" : i == 1 ? "容器材料" : "两页合计"; }

    @Override public void initGui() {
        super.initGui();
        int x = startX(), w = (tableWidth() - 8) / 3;
        for (int i = 0; i < 3; i++) {
            final int t = i;
            GuiCompat.addButton(this, new ButtonGeneric(x + i * (w + 4), 26, w, 20, titleFor(i)),
                    () -> { tab = t; page = 0; cached = null; });
        }
        int bottom = getScreenHeight() - 26;
        GuiCompat.addButton(this, new ButtonGeneric(x, bottom, w, 20, "上一页"), () -> turn(-1));
        GuiCompat.addButton(this, new ButtonGeneric(x + w + 4, bottom, w, 20, "下一页"), () -> turn(1));
        GuiCompat.addButton(this, new ButtonGeneric(x + (w + 4) * 2, bottom, w, 20, "返回备货板"),
                () -> GuiBase.openGui(parentScreen));
    }

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (dy == 0) return false;
        turn(dy < 0 ? 1 : -1);
        return true;
    }

    private void cell(GuiContext ctx, int col, int y, String value, int color) {
        int unit = tableWidth() / 9;
        int x = startX() + 4 + (col == 0 ? 0 : (1 + col * 2) * unit);
        int width = unit * (col == 0 ? 3 : 2) - 7;
        ctx.drawString(mc.font, mc.font.plainSubstrByWidth(value, width), x, y, color, false);
    }

    @Override protected void drawPanel(GuiContext ctx, int mx, int my) {
        Board b = BoardCache.board();
        int x = startX();
        if (!task.equals(b.id)) {
            ctx.drawString(mc.font, "任务已变化，请返回备货板", x, 55, 0xFFFFBB66, false);
            return;
        }
        if (cached != b) {
            cached = b;
            players = summarize(b, tab);
            turn(0);
        }
        String label = titleFor(tab) + "  " + (page + 1) + "/" + (lastPage() + 1) + "    " + b.name;
        ctx.drawString(mc.font, mc.font.plainSubstrByWidth(label, tableWidth()), x, 54, 0xFFFFD479, false);
        ctx.fill(x, 67, x + tableWidth(), 83, 0x99000000);
        int column = 0;
        for (String title : List.of("玩家", "认领", "已交付", "待交付")) cell(ctx, column++, 71, title, 0xFFBFDAD5);
        if (players.isEmpty()) ctx.drawString(mc.font, "暂无有效认领", x + 4, 89, 0xFFCCCCCC, false);
        for (int i = 0; i < pageSize(); i++) {
            int index = page * pageSize() + i;
            if (index >= players.size()) break;
            Totals row = players.get(index);
            int y = 88 + i * 17;
            ctx.fill(x, y - 4, x + tableWidth(), y + 12, (i & 1) == 0 ? 0x66000000 : 0x44000000);
            cell(ctx, 0, y, row.name(), 0xFFFFFFFF);
            cell(ctx, 1, y, ClaimText.count(row.claimed()), 0xFFFFFFFF);
            cell(ctx, 2, y, ClaimText.count(row.delivered()), 0xFF80E580);
            cell(ctx, 3, y, ClaimText.count(row.remaining()), row.remaining() == 0 ? 0xFF80E580 : 0xFFFFD479);
        }
        String note = "按件统计，排除忽略项。取出材料后保留已交付记录。";
        ctx.drawString(mc.font, mc.font.plainSubstrByWidth(note, tableWidth()), x, getScreenHeight() - 42, 0xFFCCCCCC, false);
    }
}
