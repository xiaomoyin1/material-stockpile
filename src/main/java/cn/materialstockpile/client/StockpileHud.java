package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.Board;
import cn.materialstockpile.util.BoxMath;
import cn.materialstockpile.util.ClaimText;
import cn.materialstockpile.util.ItemIds;
import fi.dy.masa.malilib.render.GuiContext;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 屏幕左上角的常驻 HUD：一个总进度条 + 缺得最多的几种材料。
 *
 * <p>数据全部来自服务端推送（{@link BoardCache}），所以组里每个人看到的数字是同一份。
 * 走 Fabric 的 HudElement 钩子注册，不和别的模组抢 HUD 位置。
 */
public final class StockpileHud implements HudElement {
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
    /** 填充物分区的小标题。 */
    private static final String FILL_TITLE = "容器填充物（单独认领）";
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
    public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return;
        }
        if (minecraft.gui != null && minecraft.gui.hud != null && minecraft.gui.hud.isHidden()) {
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
    private boolean onlyClaims, claimsFirst, allReady;
    private List<Board.Row> sortedRows, sortedFill;

    private void prepareRows(Board board, String me, ClientConfig config) {
        // 按需求从大到小固定顺序：收材料时行不会跳，收齐了才消失
        // 永远只列还缺的：收齐的行直接消失（和投影 HUD 一样）
        List<Board.Row> rows = board.sortedByNeed(true);
        // 忽略的材料不进 HUD
        rows.removeIf(row -> board.isIgnored(row.id()));
        boolean complete = board.allComplete();
        if (complete) {
            rows = List.of();
        }
        if (config.hudOnlyMyClaims && !complete) {
            rows = HudOrder.claimsOnly(rows, me);
        }
        // 自己认领的材料排前面，剩下按缺口大小
        if (config.hudClaimsFirst) {
            rows = HudOrder.claimsFirst(rows, me);
        }

        // 容器填充物：另一套列表，同样只列还缺的（忽略项不进来）
        List<Board.Row> fillRows = new java.util.ArrayList<>();
        for (Board.Row row : board.fillRows) {
            if (!board.isFillIgnored(row.id()) && row.missing() > 0) {
                fillRows.add(row);
            }
        }
        fillRows.sort((a, b) -> {
            int byMissing = Integer.compare(b.missing(), a.missing());
            return byMissing != 0 ? byMissing : a.id().compareTo(b.id());
        });
        if (config.hudOnlyMyClaims) {
            fillRows = HudOrder.claimsOnly(fillRows, me);
        }
        if (config.hudClaimsFirst) {
            fillRows = HudOrder.claimsFirst(fillRows, me);
        }

        this.sortedBoard = board;
        this.sortedPlayer = me;
        this.onlyClaims = config.hudOnlyMyClaims;
        this.claimsFirst = config.hudClaimsFirst;
        this.sortedRows = rows;
        this.sortedFill = fillRows;
        this.allReady = complete;
    }

    private void render(Minecraft minecraft, ClientConfig config, Board board, GuiGraphicsExtractor graphics) {
        GuiContext ctx = GuiContext.fromGuiGraphics(graphics);
        String me = minecraft.player == null ? "" : minecraft.player.getName().getString();
        if (config.hudOnlyMyClaims && !board.hasVisibleClaim(me)) return;
        Font font = minecraft.font;

        if (this.sortedBoard != board || !me.equals(this.sortedPlayer)
                || this.onlyClaims != config.hudOnlyMyClaims || this.claimsFirst != config.hudClaimsFirst) {
            prepareRows(board, me, config);
        }
        List<Board.Row> rows = this.sortedRows;
        List<Board.Row> fillRows = this.sortedFill;
        boolean complete = this.allReady;

        // 自己认领的都已经收齐、其它材料还没齐：没必要占着屏幕
        if (rows.isEmpty() && fillRows.isEmpty() && !complete) {
            return;
        }
        int budget = Math.max(1, config.hudRows);
        int shown = Math.min(rows.size(), budget);
        int shownFill = Math.min(fillRows.size(), Math.max(0, budget - shown));

        // 标题固定成「材料列表」，不显示投影名/文件名（和投影的材料列表 HUD 一致，也省地方）
        String title = board.multiplier > 1 ? "材料列表 ×" + board.multiplier : "材料列表";
        // 「我认领 N 项」：只看认领时它就是行数，否则用来提示被截断了多少
        String claimerSuffix = "";
        if (config.hudClaimsFirst || config.hudOnlyMyClaims) {
            int kinds = HudOrder.claimedKinds(rows, me) + HudOrder.claimedKinds(fillRows, me);
            if (kinds > 0) {
                claimerSuffix = "（我认领 " + kinds + " 项）";
            }
        }
        String right;
        int rightColor;
        if (!board.hasBox) {
            right = "未设仓库";
            rightColor = COLOR_MUTED;
        } else if (!board.boxLoaded) {
            // 人跑远了区块卸载：数字还是上一轮的，别让玩家以为是新数据
            right = "仓库未加载";
            rightColor = COLOR_MUTED;
        } else if (board.scanPercent < 100) {
            right = "清点 " + board.scanPercent + "%";
            rightColor = COLOR_MUTED;
        } else if (complete) {
            right = "已齐";
            rightColor = COLOR_GOOD;
        } else {
            String prefix = config.hudOnlyMyClaims ? "我 缺 " : "缺 ";
            right = this.countsInBoxes(config)
                    ? prefix + (this.claimBoxes(rows) + this.claimBoxes(fillRows)) + " 盒"
                    : prefix + ItemIds.count(this.claimMissing(rows) + this.claimMissing(fillRows));
            rightColor = COLOR_BAD;
        }

        int pad = 4;
        int iconWidth = config.hudShowIcons ? 12 : 0;
        // 物品图标是 16×16，行高必须跟着走，否则图标会压到下一行
        int rowHeight = config.hudShowIcons ? 16 : 11;
        // 宽度按「需求」算：收集过程中数字变短，面板也不会跟着缩
        int contentWidth = Math.max(font.width(title) + 4 + font.width(claimerSuffix) + 8
                + Math.max(font.width(right), font.width(this.rightWidthText(config, board))), 110);

        for (int i = 0; i < shown; i++) {
            Board.Row row = rows.get(i);
            String name = this.rowLabel(row, me);
            contentWidth = Math.max(contentWidth,
                    iconWidth + font.width(name) + 10 + Math.max(font.width(this.missingTextWidest(config, row)),
                            font.width(this.missingText(config, row))));
        }
        for (int i = 0; i < shownFill; i++) {
            Board.Row row = fillRows.get(i);
            String name = this.rowLabel(row, me);
            contentWidth = Math.max(contentWidth,
                    iconWidth + font.width(name) + 10 + Math.max(font.width(this.missingTextWidest(config, row)),
                            font.width(this.missingText(config, row))));
        }
        if (shownFill > 0) {
            contentWidth = Math.max(contentWidth, font.width(FILL_TITLE) + 4);
        }

        int width = contentWidth + pad * 2;
        int headerHeight = 12 + (config.hudShowBar ? 6 : 0);
        int bodyRows = complete
                ? 1
                : shown + (shownFill > 0 ? shownFill + 1 : 0);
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

        if (config.hudShowBar) {
            int barX = x + pad;
            int barY = y + 13;
            int barWidth = width - pad * 2;
            double progress = board.combinedProgress();
            ctx.fill(barX, barY, barX + barWidth, barY + 3, COLOR_BAR_BG);
            int filled = (int) Math.round(barWidth * progress);
            if (filled > 0) {
                ctx.fill(barX, barY, barX + Math.min(filled, barWidth), barY + 3,
                        complete ? COLOR_GOOD : COLOR_BAR_FG);
            }
        }

        int rowY = y + headerHeight;
        if (complete) {
            ctx.drawString(font, "材料齐了，可以开工", x + pad, rowY + 4, COLOR_GOOD, false);
        } else {
            int textOffset = (rowHeight - 8) / 2;
            for (int i = 0; i < shown; i++) {
                this.drawRow(ctx, font, x, rowY, width, pad, iconWidth, textOffset, config, me, rows.get(i));
                rowY += rowHeight;
            }
            if (shownFill > 0) {
                // 分隔行：下面是容器填充物那一套（单独认领、单独缺口）
                ctx.drawString(font, FILL_TITLE, x + pad, rowY + textOffset, COLOR_ACCENT, false);
                rowY += rowHeight;
                for (int i = 0; i < shownFill; i++) {
                    this.drawRow(ctx, font, x, rowY, width, pad, iconWidth, textOffset, config, me,
                            fillRows.get(i));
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
        String missing = this.missingText(config, row);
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

    /** 一行里「还差多少」的文字：满盒 + 组 + 个，或者纯个数。 */
    private String missingText(ClientConfig config, Board.Row row) {
        if (!this.countsInBoxes(config)) {
            return ItemIds.count(row.missing());
        }
        return BoxMath.compact(row.missing(), this.maxStackSize(row.id()));
    }

    /** 算「最宽」的缺口文字（按需求算），给面板宽度用：收集过程中宽度不变。 */
    private String missingTextWidest(ClientConfig config, Board.Row row) {
        if (!this.countsInBoxes(config)) {
            return ItemIds.count(row.need());
        }
        return BoxMath.compact(row.need(), this.maxStackSize(row.id()));
    }

    /** 右上角那个总缺口的最宽形态（按需求算），同样只用于宽度。 */
    private String rightWidthText(ClientConfig config, Board board) {
        long value;
        if (this.countsInBoxes(config)) {
            value = 0;
            for (Board.Row row : board.rows) {
                value += BoxMath.boxesFor(Math.max(0, row.need()), this.maxStackSize(row.id()));
            }
        } else {
            value = board.totalNeed();
        }
        String prefix = config.hudOnlyMyClaims ? "我 缺 " : "缺 ";
        return prefix + value + (this.countsInBoxes(config) ? " 盒" : "");
    }

    /** 只看自己认领时，右上角报的缺口（盒）。 */
    private long claimBoxes(List<Board.Row> rows) {
        long sum = 0;
        for (Board.Row row : rows) {
            if (row.missing() > 0) {
                sum += BoxMath.boxesFor(row.missing(), this.maxStackSize(row.id()));
            }
        }
        return sum;
    }

    /** 只看自己认领时，右上角报的缺口（个）。 */
    private long claimMissing(List<Board.Row> rows) {
        long sum = 0;
        for (Board.Row row : rows) {
            sum += Math.max(0, row.missing());
        }
        return sum;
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
}
