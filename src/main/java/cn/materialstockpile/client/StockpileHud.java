package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.Board;
import cn.materialstockpile.util.MaterialAmounts;
import cn.materialstockpile.util.ItemIds;
import fi.dy.masa.malilib.render.GuiContext;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 屏幕左上角的常驻 HUD：当前页进度条和按总需求排列的材料。
 *
 * <p>服务端推送仓库库存与交付记录，个人背包只在本地叠加。
 * 走 Fabric 的 HudElement 钩子注册，不和别的模组抢 HUD 位置。
 */
public final class StockpileHud implements GuiCompat.Hud {
    private static final Identifier HUD_ID = Identifier.parse("material_stockpile:hud");

    private static final int COLOR_BG = 0xC0101010;
    private static final int COLOR_BORDER = 0xFF3C3C3C;
    private static final int COLOR_TEXT = 0xFFFFFFFF;
    private static final int COLOR_MUTED = 0xFF9C9C9C;
    /** 数量用金色，和投影的材料列表一致。 */
    private static final int COLOR_COUNT = 0xFFFFD24A;
    private static final int COLOR_BAD = 0xFFFF7070;
    private static final int COLOR_GOOD = 0xFF5FD75F;
    /** 分区标题 / 强调色。 */
    private static final int COLOR_ACCENT = 0xFFFFD479;

    private static final int COLOR_BAR_BG = 0xFF2A2A2A;
    private static final int COLOR_BAR_FG = 0xFF4A90E2;
    /** 认领人名字用的暗金色。 */
    private static final int COLOR_CLAIM = 0xFFC9B458;
    /** HUD 里认领人名字最多占多宽，防止人多时把 HUD 撑得太宽。 */

    private final Map<String, ItemStack> stackCache = new HashMap<>();
    /** 物品 id -> 堆叠上限，算盒数用。 */
    private final Map<String, Integer> stackSizes = new HashMap<>();

    public static void register() {
        try {
            if (!FabricLoader.getInstance().isModLoaded("fabric-rendering-v1")) {
                MaterialStockpile.LOGGER.warn("[备货板] 没有 fabric-rendering-v1，HUD 不可用（界面仍可打开）");
                return;
            }
            // GuiContext 来自 MaLiLib，缺少它时整个 HUD 渲染类都不可用
            if (!FabricLoader.getInstance().isModLoaded("malilib")) {
                MaterialStockpile.LOGGER.warn("[备货板] 没有 MaLiLib，HUD 不可用（界面仍可打开）");
                return;
            }
            HudElementRegistry.addLast(HUD_ID, new StockpileHud());
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 注册 HUD 失败", t);
        }
    }

    @Override
    public void drawHud(GuiGraphicsExtractor graphics) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return;
        }
        if (HudVisibility.isHidden(minecraft)) {
            return;
        }
        ClientConfig config = ClientConfig.get();
        if (!config.hudEnabled) {
            return;
        }
        Board board = BoardCache.board();
        if (board == null || board.isEmpty()) {
            return;
        }
        try {
            this.render(minecraft, config, board, graphics);
        } catch (Throwable t) {
            // HUD 崩一下不该拖垮游戏
            MaterialStockpile.LOGGER.warn("[备货板] HUD 渲染失败", t);
        }
    }

    // 同一份快照重复渲染时复用排序结果。切任务、背包变化或切换过滤选项才重算。
    private Board sortedBoard;
    private String sortedPlayer;
    private boolean onlyClaims, claimsFirst, allReady, boxes;
    private MaterialAmounts.Totals buildingTotals, fillTotals;
    private HudOrder.WarehouseStatus warehouseStatus;
    private String readyText;
    private Board.Summary progress;
    private int claimedKinds;
    private boolean hasClaims;
    private List<Board.Row> sortedRows, sortedFill;

    private void prepareRows(Board board, String me, ClientConfig config) {
        // 个人 HUD 只展示自己的份额，不改动备货板。未完成项按目标量固定排序。
        Board display = config.hudOnlyMyClaims ? HudOrder.myShare(board, me) : board;
        this.hasClaims = !display.isEmpty();
        this.progress = BoardCache.summary(display);
        List<Board.Row> rows = display.sortedByNeed(true);
        rows.removeIf(row -> display.isIgnored(row.id()));
        List<Board.Row> fillRows = display.pendingFillByNeed();
        if (config.hudClaimsFirst && !config.hudOnlyMyClaims) {
            rows = HudOrder.claimsFirst(rows, me);
            fillRows = HudOrder.claimsFirst(fillRows, me);
        }
        this.claimedKinds = config.hudOnlyMyClaims ? display.rows.size() + display.fillRows.size()
                : config.hudClaimsFirst ? HudOrder.claimedKinds(rows, me) + HudOrder.claimedKinds(fillRows, me) : 0;

        this.sortedBoard = board;
        this.sortedPlayer = me;
        this.onlyClaims = config.hudOnlyMyClaims;
        this.claimsFirst = config.hudClaimsFirst;
        this.sortedRows = rows;
        this.sortedFill = fillRows;
        this.warehouseStatus = CompletionNotice.statusFor(board);
        this.allReady = this.warehouseStatus.allReady();
        this.readyText = rows.isEmpty() && fillRows.isEmpty()
                ? HudOrder.readyText(display, me, this.onlyClaims, this.warehouseStatus) : "";
        this.boxes = this.countsInBoxes(config);
        this.buildingTotals = MaterialAmounts.totals(rows, List.of(), this.boxes, this::maxStackSize);
        this.fillTotals = MaterialAmounts.totals(List.of(), fillRows, this.boxes, this::maxStackSize);
    }

    private void render(Minecraft minecraft, ClientConfig config, Board board, GuiGraphicsExtractor graphics) {
        GuiContext ctx = GuiContext.fromGuiGraphics(graphics);
        String me = minecraft.player == null ? "" : minecraft.player.getName().getString();
        Font font = minecraft.font;

        if (this.sortedBoard != board || !me.equals(this.sortedPlayer)
                || this.onlyClaims != config.hudOnlyMyClaims || this.claimsFirst != config.hudClaimsFirst
                || this.boxes != this.countsInBoxes(config)) {
            prepareRows(board, me, config);
        }
        if (!this.warehouseStatus.hasDemand() || (this.onlyClaims && !this.hasClaims)) return;
        Board.KindCounts counts = BoardCache.kinds(board);
        boolean fill = HudOrder.useFillProgress(BoardCache.fillPageSelected(),
                !this.sortedRows.isEmpty(), !this.sortedFill.isEmpty(), this.progress.kinds());
        // 当前进度对应的材料优先显示。另一类的缺口在下方单列，不再绘制第二条进度。
        List<Board.Row> rows = fill ? this.sortedFill : this.sortedRows;
        List<Board.Row> otherRows = fill ? this.sortedRows : this.sortedFill;
        String otherTitle = fill ? "建筑材料（单独认领）" : "容器填充物（单独认领）";
        boolean showSummary = rows.isEmpty() && otherRows.isEmpty();
        MaterialAmounts.Totals totals = fill ? this.fillTotals : this.buildingTotals;
        String warning = this.warehouseStatus.warning();
        int budget = Math.max(1, config.hudRows);
        int shown = Math.min(rows.size(), budget);
        int shownOther = Math.min(otherRows.size(), Math.max(0, budget - shown));

        // 标题始终给出整个任务的去重总数，不受行数和「只看我认领」过滤影响。
        String title = "材料" + (board.multiplier > 1 ? " ×" + board.multiplier : "")
                + "　共 " + ItemIds.count(counts.total()) + " 种";
        String claimerSuffix = this.claimedKinds == 0 ? "" : "（我认领 " + this.claimedKinds + " 项）";
        String prefix = (this.onlyClaims ? "我·" : "") + (fill ? "容器缺 " : "建筑缺 ");
        String right = showSummary ? "" : prefix + totals.missing();
        int rightColor = warning.isEmpty() ? COLOR_BAD : COLOR_ACCENT;

        int pad = 4;
        int iconWidth = config.hudShowIcons ? 12 : 0;
        // 物品图标是 16×16，行高必须跟着走，否则图标会压到下一行
        int rowHeight = config.hudShowIcons ? 16 : 11;
        // 宽度按「需求」算：收集过程中数字变短，面板也不会跟着缩
        int contentWidth = Math.max(font.width(title) + 4 + font.width(claimerSuffix) + 8
                + Math.max(font.width(right), showSummary ? 0 : font.width(prefix + totals.required())), 110);
        contentWidth = Math.max(contentWidth, Math.max(font.width(warning), font.width(this.readyText)));

        for (int i = 0; i < shown; i++) {
            Board.Row row = rows.get(i);
            String name = this.rowLabel(row, me);
            contentWidth = Math.max(contentWidth,
                    iconWidth + font.width(name) + 10 + Math.max(font.width(this.amountText(row, row.need())),
                            font.width(this.amountText(row, row.missing()))));
        }
        for (int i = 0; i < shownOther; i++) {
            Board.Row row = otherRows.get(i);
            String name = this.rowLabel(row, me);
            contentWidth = Math.max(contentWidth,
                    iconWidth + font.width(name) + 10 + Math.max(font.width(this.amountText(row, row.need())),
                            font.width(this.amountText(row, row.missing()))));
        }
        if (shownOther > 0) {
            contentWidth = Math.max(contentWidth, font.width(otherTitle) + 4);
        }

        int width = contentWidth + pad * 2;
        int headerHeight = 14 + 11 + (config.hudShowBar ? 6 : 0) + (warning.isEmpty() ? 0 : 12);
        int bodyRows = showSummary
                ? 1
                : shown + (shownOther > 0 ? shownOther + 1 : 0);
        if (bodyRows < 1) {
            bodyRows = 1;
        }
        int bodyHeight = bodyRows * rowHeight;
        int height = headerHeight + bodyHeight + pad;

        float scale = (float) Math.max(0.5, config.hudScale);
        // 画布尺寸要除回去，因为下面会把整体按 scale 放大/缩小
        int canvasWidth = (int) (graphics.guiWidth() / scale);
        int canvasHeight = (int) (graphics.guiHeight() / scale);
        int[] pos = HudAnchor.compute(config.hudAnchor, canvasWidth, canvasHeight, width, height,
                config.hudMarginX, config.hudMarginY);

        ctx.pose().pushMatrix();
        if (scale != 1.0F) {
            ctx.pose().scale(scale, scale);
        }

        int x = pos[0];
        int y = pos[1];
        ctx.fill(x, y, x + width, y + height, COLOR_BG);
        ctx.outline(x, y, width, height, COLOR_BORDER);

        ctx.drawString(font, title, x + pad, y + 3, COLOR_TEXT, false);
        int cursorX = x + pad + font.width(title) + 4;
        if (!claimerSuffix.isEmpty()) {
            ctx.drawString(font, claimerSuffix, cursorX, y + 3, COLOR_CLAIM, false);
        }
        ctx.drawString(font, right, x + width - pad - font.width(right), y + 3, rightColor, false);

        Board.Region region = board.region(fill);
        boolean verified = region.hasBox() && region.loaded() && region.scanPercent() >= 100;
        drawProgress(ctx, font, x + pad, y + 14, contentWidth, fill ? "填充" : "建筑",
                fill ? this.progress.fillProgress() : this.progress.progress(), config.hudShowBar, verified);

        int rowY = y + headerHeight;
        if (!warning.isEmpty()) {
            ctx.drawString(font, warning, x + pad, rowY - 11, COLOR_ACCENT, false);
        }
        if (showSummary) {
            ctx.drawString(font, this.readyText, x + pad, rowY + (rowHeight - 8) / 2,
                    this.allReady ? COLOR_GOOD : warning.isEmpty() ? COLOR_TEXT : COLOR_MUTED, false);
        } else {
            int textOffset = (rowHeight - 8) / 2;
            for (int i = 0; i < shown; i++) {
                this.drawRow(ctx, font, x, rowY, width, pad, iconWidth, textOffset, config, me, rows.get(i));
                rowY += rowHeight;
            }
            if (shownOther > 0) {
                ctx.drawString(font, otherTitle, x + pad, rowY + textOffset, COLOR_ACCENT, false);
                rowY += rowHeight;
                for (int i = 0; i < shownOther; i++) {
                    this.drawRow(ctx, font, x, rowY, width, pad, iconWidth, textOffset, config, me,
                            otherRows.get(i));
                    rowY += rowHeight;
                }
            }
        }

        ctx.pose().popMatrix();
    }

    /** 我认领过的材料前面打颗星，一眼看出哪些是自己负责的。 */
    /** 画一行：图标 + 名字 + 缺口。 */
    private void drawRow(GuiContext ctx, Font font, int x, int rowY, int width, int pad,
                         int iconWidth, int textOffset, ClientConfig config, String me,
                         Board.Row row) {
        if (config.hudShowIcons) {
            ItemStack stack = this.stackFor(row.id());
            if (!stack.isEmpty()) {
                ctx.renderItem(stack, x + pad, rowY);
            }
        }
        String name = this.rowLabel(row, me);
        String missing = this.amountText(row, row.missing());
        ctx.drawString(font, name, x + pad + iconWidth, rowY + textOffset, COLOR_TEXT, false);
        int missingX = x + width - pad - font.width(missing);
        ctx.drawString(font, missing, missingX, rowY + textOffset, COLOR_COUNT, false);
    }

    /** 行的图标：填充物优先用服务端样本还原出来的（装了东西的潜影盒）。 */
    private ItemStack stackFor(String itemId) {
        ItemStack sample = HudFillIcons.icon(BoardCache.board(), itemId);
        if (sample != null && !sample.isEmpty()) {
            return sample;
        }
        return this.stack(cn.materialstockpile.util.ItemSignature.baseId(itemId));
    }

    private String rowLabel(Board.Row row, String me) {
        String name = cn.materialstockpile.util.ItemSignature.hasVariant(row.id())
                ? HudFillIcons.label(BoardCache.board(), row.id())
                : ItemIds.displayName(row.id());
        return row.claimBy(me) > 0 ? "★ " + name : name;
    }

    /** 是否按潜影盒显示缺口（默认是；配置成 items 就显示个数）。 */
    private boolean countsInBoxes(ClientConfig config) {
        return !"items".equalsIgnoreCase(config.hudCountMode);
    }

    /** 实际绘制和预留宽度使用同一种单位。 */
    private String amountText(Board.Row row, int amount) {
        return MaterialAmounts.hud(row.id(), amount, this.boxes, this.boxes ? this.maxStackSize(row.id()) : 1);
    }

    /** 物品的堆叠上限，按 id 缓存（石头 64 / 末影珍珠 16 / 工具 1）。 */
    private int maxStackSize(String itemId) {
        return this.stackSizes.computeIfAbsent(itemId, key -> {
            Item item = ItemIds.item(key);
            if (item == null) {
                return 64;
            }
            try {
                return Math.max(1, new ItemStack(item).getMaxStackSize());
            } catch (Throwable t) {
                return 64;
            }
        });
    }

    private ItemStack stack(String id) {
        return this.stackCache.computeIfAbsent(id, key -> {
            Item item = ItemIds.item(key);
            return item == null ? ItemStack.EMPTY : new ItemStack(item);
        });
    }
    private static void drawProgress(GuiContext ctx, Font font, int x, int y, int width,
                                     String label, double progress, boolean bar, boolean verified) {
        int color = !verified ? COLOR_MUTED : progress >= 1 ? COLOR_GOOD : COLOR_BAR_FG;
        ctx.drawString(font, label + " " + ItemIds.formatPercent(progress), x, y, color, false);
        if (bar) {
            ctx.fill(x, y + 10, x + width, y + 13, COLOR_BAR_BG);
            int filled = (int) (width * progress);
            if (filled > 0) ctx.fill(x, y + 10, x + filled, y + 13, color);
        }
    }
}
