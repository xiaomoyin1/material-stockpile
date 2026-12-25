package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.net.ClientOps;
import cn.materialstockpile.net.TaskList;
import cn.materialstockpile.util.BoxMath;
import cn.materialstockpile.util.MaterialAmounts;
import cn.materialstockpile.util.ClaimPlanner;
import cn.materialstockpile.util.ClaimText;
import cn.materialstockpile.util.ItemIds;
import cn.materialstockpile.util.RowBand;
import cn.materialstockpile.util.ScrollBar;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.button.ButtonOnOff;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.render.RenderUtils;
import fi.dy.masa.malilib.util.StringUtils;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 备货板界面：左边是所有任务（点一下切换），右边是选中任务的材料明细和认领。
 *
 * <p>从 Litematica 的投影配置菜单点「备货板」进来时，会自动切到那份投影对应的任务。
 */
public final class StockpileScreen extends GuiCompat.Panel {
    /** 任务行有两行字（名字 + 文件名），所以高一点。 */
    private static final int TASK_ROW_HEIGHT = 22;
    private static final int ITEM_ROW_HEIGHT = 16;
    private static final int TASK_PANEL_WIDTH = 140;
    private static final int GAP = 6;
    private static final int INFO_TOP = 100;
    private static final int INFO_LINES = 5;
    private static final int INFO_LINE_HEIGHT = 11;

    private static final int COLOR_TEXT = 0xFFFFFFFF;
    private static final int COLOR_MUTED = 0xFF9C9C9C;
    private static final int COLOR_BAD = 0xFFFF7070;
    private static final int COLOR_GOOD = 0xFF5FD75F;
    private static final int COLOR_ACCENT = 0xFFFFD479;
    /** 认领人名字用的暗金色，和灰色的数字区分开。 */
    private static final int COLOR_CLAIM = 0xFFC9B458;
    private static final int COLOR_PANEL_BG = 0x40000000;
    private static final int COLOR_PANEL_BORDER = 0xFF3C3C3C;
    private static final int COLOR_ROW_HOVER = 0x18FFFFFF;
    private static final int COLOR_ROW_SELECTED = 0x40FFFFFF;
    /** 框选时盖住的行。 */
    private static final int COLOR_ROW_BAND = 0x30FFD479;

    /** 从投影配置菜单进来时带上那份投影的任务 id / 放置对象。 */
    private String initialTaskId;
    private final SchematicPlacement placement;

    private int taskScroll;
    private final ScrollBar.Pages scrolls = new ScrollBar.Pages();
    // 材料列表滚动条的几何（绘制时记下来，鼠标拖动要用）
    private boolean scrollDragging;
    private int scrollDragStartY;
    private int scrollDragStartScroll;
    private int barLeft, barRight, barTop, barHeight, trackTop, trackHeight, scrollRange;
    /** 当前选中的材料（可多选）：点一下加入，再点一下移除。 */
    private final java.util.LinkedHashSet<String> selectedItems = new java.util.LinkedHashSet<>();
    /** 容器填充物面板的选择（和建筑材料分开）。 */
    private final java.util.LinkedHashSet<String> selectedFill = new java.util.LinkedHashSet<>();
    /** 右侧面板：false = 建筑材料，true = 容器填充物。 */
    private boolean containerView;
    private String pageTask;
    private ButtonGeneric containerButton;
    /** 服务端下发的填充物样本 → 物品栈（画带内容物的潜影盒图标）。 */
    private java.util.Map<String, ItemStack> fillIcons = java.util.Map.of();
    private String fillIconsFor = "";
    private Board sortedBoard;
    private boolean sortedFill;
    private List<Board.Row> sortedRows;
    private ButtonGeneric selectAllButton;
    /** Shift+拖动框选状态。 */
    private boolean bandSelecting;
    private int bandStartY;
    private int bandCurrentY;
    private String status = "";

    public StockpileScreen() {
        this(null, null);
    }

    public StockpileScreen(String taskId, SchematicPlacement placement) {
        this.initialTaskId = taskId;
        this.placement = placement;
        this.setTitle(StringUtils.translate("material_stockpile.gui.title"));
    }

    // ------------------------------------------------------------------
    // 初始化
    // ------------------------------------------------------------------

    @Override
    public void initGui() {
        super.initGui();
        // 重开界面时清掉半截的框选
        this.bandSelecting = false;

        // 从投影配置菜单进来：先把选中项切到这份投影对应的任务
        if (this.initialTaskId != null && !this.initialTaskId.isBlank()
                && !this.initialTaskId.equals(BoardCache.selectedId())) {
            BoardCache.select(this.initialTaskId);
        }

        this.syncTaskPage();
        this.initialTaskId = null; // 从倍数窗口返回时，不要重新跳回入口投影。
        int width = this.contentWidth();
        int left = this.contentLeft();
        int gap = 4;
        int quarter = (width - gap * 3) / 4;
        int y = 26;

        GuiCompat.addButton(this, new ButtonGeneric(left, y, quarter, 20,
                        StringUtils.translate("material_stockpile.gui.from_projection")),
                () -> this.applyTask());

        // 没加载的投影也能建任务：直接从磁盘上的 .litematic 算材料
        GuiCompat.addButton(this, new ButtonGeneric(left + quarter + gap, y, quarter, 20,
                        StringUtils.translate("material_stockpile.gui.from_file")),
                () -> this.openFileBrowser());

        GuiCompat.addButton(this, new ButtonGeneric(left + (quarter + gap) * 2, y, quarter, 20,
                        StringUtils.translate("material_stockpile.gui.refresh")),
                () -> this.applyRefresh());

        GuiCompat.addButton(this, new ButtonGeneric(left + (quarter + gap) * 3, y, quarter, 20,
                        StringUtils.translate("material_stockpile.gui.multiplier")),
                () -> this.openMultiplier());

        // HUD 开关 / HUD 位置 / 只看认领 / 选区设为仓库 都已经挪进配置面板，这里不再重复摆按钮
        y += 24;
        GuiCompat.addButton(this, new ButtonGeneric(left, y, quarter, 20,
                        StringUtils.translate("material_stockpile.gui.delete_task")),
                () -> this.applyDelete());

        // 容器材料：切换右侧面板显示「容器填充物」（同一页切换，不另开窗口）
        this.containerButton = new ButtonGeneric(left + quarter + gap, y, quarter, 20,
                this.containerButtonLabel());
        GuiCompat.addButton(this, this.containerButton, () -> this.toggleContainerView());

        // 忽略所选：不计入需求，也不显示在 HUD（和投影材料列表的「忽略」一个意思）
        GuiCompat.addButton(this, new ButtonGeneric(left + (quarter + gap) * 2, y, quarter, 20,
                        StringUtils.translate("material_stockpile.gui.ignore_selected")),
                () -> this.toggleIgnoreSelected());

        // 和 Litematica 同款的 MaLiLib 配置面板（含改键）
        GuiCompat.addButton(this, new ButtonGeneric(left + (quarter + gap) * 3, y, quarter, 20,
                        StringUtils.translate("material_stockpile.gui.configs")),
                () -> this.openConfigGui());

        y += 24;
        GuiCompat.addButton(this, new ButtonGeneric(left, y, quarter, 20,
                        StringUtils.translate("material_stockpile.gui.claim_all")),
                () -> this.claimRest());

        // 一键认领：不用先选，把所有还缺的材料都认到自己上限
        GuiCompat.addButton(this, new ButtonGeneric(left + (quarter + gap) * 1, y, quarter, 20,
                        StringUtils.translate("material_stockpile.gui.claim_everything")),
                () -> this.claimEverything());

        GuiCompat.addButton(this, new ButtonGeneric(left + (quarter + gap) * 2, y, quarter, 20,
                        StringUtils.translate("material_stockpile.gui.claim_release")),
                () -> this.releaseClaim());

        this.selectAllButton = new ButtonGeneric(left + (quarter + gap) * 3, y, quarter, 20, selectAllLabel());
        GuiCompat.addButton(this, this.selectAllButton, () -> this.toggleSelectAll());
    }


    // ------------------------------------------------------------------
    // 动作
    // ------------------------------------------------------------------

    private void applyTask() {
        LitematicaBridge.Outcome outcome = this.placement != null
                ? LitematicaBridge.buildTaskFor(this.placement)
                : LitematicaBridge.buildTask();
        if (outcome.failed()) {
            this.status = outcome.message();
            return;
        }
        if (this.send(outcome.json())) {
            this.status = "已把这份投影的材料清单提交给服务端";
        }
    }

    /** 打开配置面板（MaLiLib 的 GuiConfigsBase，和 Litematica 配置页同一个外观）。 */
    private void openConfigGui() {
        try {
            GuiBase.openGui(new GuiStockpileConfigs(this));
        } catch (Throwable t) {
            this.status = "打开配置面板失败：" + t;
        }
    }

    /** 打开文件浏览器：没加载进世界的 .litematic 也能直接建任务。 */
    private void openFileBrowser() {
        try {
            StockpileFileBrowserScreen browser = new StockpileFileBrowserScreen();
            browser.setParent(this);
            GuiBase.openGui(browser);
        } catch (Throwable t) {
            this.status = "打开文件浏览器失败：" + t;
        }
    }

    private void openMultiplier() {
        Board board = BoardCache.board();
        if (board == null || board.id.isBlank() || board.isEmpty()) {
            this.status = "先创建或选中一个备货任务";
            return;
        }
        GuiBase.openGui(new MultiplierScreen(this, board));
    }

    private void applyRefresh() {
        String taskId = BoardCache.selectedId();
        if (taskId == null || taskId.isBlank()) {
            this.status = "先在左边选一份任务";
            return;
        }
        if (this.send(ClientOps.refresh(taskId))) {
            this.status = "已请求重新清点";
        }
    }

    private void applyDelete() {
        Board board = BoardCache.board();
        if (board.id == null || board.id.isBlank()) {
            this.status = "没有选中的任务";
            return;
        }
        if (this.send(ClientOps.delete(board.id))) {
            this.status = "已请求删除当前任务";
            this.selectedItems.clear();
            this.selectedFill.clear();
        }
    }

    // ------------------------------------------------------------------
    // 两套收集模式（建筑材料 / 容器填充物）共用的小工具
    // ------------------------------------------------------------------

    /** 当前面板对应的那套列表。 */
    private String listKind() {
        return this.containerView ? ClientOps.LIST_FILL : ClientOps.LIST_BLOCK;
    }

    /** 当前面板的选择集合。 */
    private java.util.LinkedHashSet<String> selection() {
        return this.containerView ? this.selectedFill : this.selectedItems;
    }

    /** 当前面板的行（已排序）。 */
    private List<Board.Row> currentRows() {
        Board board = BoardCache.board();
        if (board != this.sortedBoard || this.sortedFill != this.containerView) {
            this.sortedBoard = board;
            this.sortedFill = this.containerView;
            this.sortedRows = this.containerView ? board.sortedFillDisplay() : board.sortedForDisplay();
            // 重新导入同一任务后，删除已不存在的选项，保留已齐项以便批量撤销。
            var selected = this.selection();
            if (!selected.isEmpty()) {
                var live = new java.util.HashSet<String>();
                for (Board.Row row : this.sortedRows) live.add(row.id());
                if (selected.retainAll(live)) this.refreshSelectAllLabel();
            }
        }
        return this.sortedRows;
    }

    /** 当前面板里还缺的行。 */
    private List<Board.Row> currentMissingRows() {
        return BoardCache.board().missingRows(this.containerView, this.currentRows());
    }

    private boolean ignoredInMode(String itemId) {
        Board board = BoardCache.board();
        return this.containerView ? board.isFillIgnored(itemId) : board.isIgnored(itemId);
    }

    private String modeName() {
        return this.containerView ? "填充物" : "材料";
    }

    /** 容器的按钮文字：当前显示填充物时提示切回材料列表。 */
    private String containerButtonLabel() {
        return StringUtils.translate(this.containerView
                ? "material_stockpile.gui.container_back_to_materials"
                : "material_stockpile.gui.container_materials");
    }

    /** 切换右侧面板：建筑材料和容器填充物之间来回切。 */
    private void toggleContainerView() {
        BoardCache.setFillPage(!this.containerView);
        this.applyPage(!this.containerView);
        if (!this.containerView) {
            this.status = "已切回建筑材料列表";
            return;
        }

        // 填充物由服务端下发（建任务时客户端把投影里的容器内容一起提交）
        Board board = BoardCache.board();
        int fillRows = board.fillRows.size();
        if (fillRows > 0) {
            this.status = "容器填充物：" + BoardCache.kinds(board).fill() + " 种，可单独认领";
            return;
        }
        if (!ClientConfig.get().countContainerContents) {
            this.status = "任务里没有填充物：配置面板「容器填充物计入备货」关着";
            return;
        }
        if (LitematicaBridge.rebuildCurrentTask()) {
            this.status = "已请求按当前倍数补充容器材料，请等待服务端同步";
        } else {
            this.status = "任务里还没有填充物：点「建任务」重建一次（建任务时会把容器内容一起提交）";
        }
    }

    private void syncTaskPage() {
        String id = BoardCache.selectedId();
        if (id.equals(this.pageTask)) return;
        this.pageTask = id;
        this.scrolls.reset();
        this.applyPage(BoardCache.fillPageSelected());
    }

    private void applyPage(boolean fill) {
        this.containerView = fill;
        this.selectedItems.clear();
        this.selectedFill.clear();
        this.scrollDragging = false;
        this.bandSelecting = false;
        this.barHeight = 0;
        if (this.containerButton != null) {
            this.containerButton.setDisplayString(this.containerButtonLabel());
        }
        this.refreshSelectAllLabel();
    }

    /**
     * 一键认领全部材料：不用先选，把所有**还缺**的材料都认领到自己的上限。
     *
     * <p>只认领还缺的（仓库里已经收齐的不再占额度）。
     */
    private void claimEverything() {
        List<Board.Row> rows = this.currentMissingRows();
        if (rows.isEmpty()) {
            this.status = "没有还缺的材料";
            return;
        }
        this.submitClaims(ClaimPlanner.planFillMissing(rows, this.myName()), "已提交认领");
    }

    /** 把所有选中材料的无人认领余额都认领掉。 */
    private void claimRest() {
        List<Board.Row> rows = this.selectedRows();
        if (rows.isEmpty()) {
            this.status = "先在右边点一种（或多种）材料";
            return;
        }
        this.submitClaims(ClaimPlanner.planFill(this.claimable(rows), this.myName()), "已提交认领");
    }

    /** 撤销我在所有选中材料上的认领。 */
    private void releaseClaim() {
        List<Board.Row> rows = this.selectedRows();
        if (rows.isEmpty()) {
            this.status = "先在右边点一种（或多种）材料";
            return;
        }
        this.submitClaims(ClaimPlanner.planRelease(this.claimable(rows), this.myName()), "已提交撤销");
    }

    /** 忽略 / 取消忽略选中的材料（只影响当前面板那一套列表）。 */
    private void toggleIgnoreSelected() {
        List<Board.Row> rows = this.selectedRows();
        if (rows.isEmpty()) {
            this.status = "先在右边点一种（或多种）材料";
            return;
        }
        Board board = BoardCache.board();
        if (board.id == null || board.id.isBlank()) {
            this.status = "没有选中的任务";
            return;
        }
        List<String> ids = new ArrayList<>();
        int ignored = 0;
        for (Board.Row row : rows) {
            ids.add(row.id());
            if (this.ignoredInMode(row.id())) {
                ignored++;
            }
        }
        // 只要还有没忽略的，就整批忽略；全忽略了再点就是取消
        boolean on = ignored < ids.size();
        if (this.sendList(ClientOps.ignore(board.id, this.listKind(), ids, on))) {
            this.status = (on ? "已提交忽略 " : "已提交取消忽略 ") + ids.size() + " 项" + this.modeName();
        }
    }

    private void toggleSelectAll() {
        var selected = this.selection();
        if (!selected.isEmpty()) {
            selected.clear();
            this.status = "已清空选择";
        } else {
            for (Board.Row row : this.currentMissingRows()) selected.add(row.id());
            this.status = selected.isEmpty() ? "没有还缺的" + this.modeName()
                    : "已选中全部缺口，共 " + ItemIds.count(selected.size()) + " 项" + this.modeName();
        }
        this.refreshSelectAllLabel();
    }

    private String selectAllLabel() {
        return StringUtils.translate(this.selection().isEmpty()
                ? "material_stockpile.gui.select_all"
                : "material_stockpile.gui.clear_selection");
    }

    private void refreshSelectAllLabel() {
        if (this.selectAllButton != null) {
            this.selectAllButton.setDisplayString(selectAllLabel());
        }
    }


    /** 认领相关一律跳过当前面板里的「已忽略」项。 */
    private List<Board.Row> claimable(List<Board.Row> rows) {
        List<Board.Row> out = new ArrayList<>();
        for (Board.Row row : rows) {
            if (!this.ignoredInMode(row.id())) {
                out.add(row);
            }
        }
        return out;
    }

    /** 把「某项认领到多少」的批量计划发给服务端（带上当前是哪一套列表）。 */
    private void submitClaims(java.util.Map<String, Integer> plan, String actionVerb) {
        if (plan.isEmpty()) {
            this.status = "没有可变化的认领（可能已经到上限了）";
            return;
        }
        Board board = BoardCache.board();
        if (board.id == null || board.id.isBlank()) {
            this.status = "没有选中的任务";
            return;
        }
        if (!this.sendList(ClientOps.claimBatch(board.id, this.listKind(), plan))) {
            return;
        }
        this.status = actionVerb + " " + ItemIds.count(plan.size()) + " 项" + this.modeName();
    }

    private boolean sendList(String json) {
        if (NetRoute.sendList(json)) return true;
        this.status = "批量操作未能完整发送，请检查连接并刷新后重试。";
        return false;
    }

    private boolean send(String json) {
        if (!NetRoute.send(json)) {
            this.status = "未能提交。请检查连接，大清单需要服务端更新到 2.43.2 或更高版本。";
            return false;
        }
        return true;
    }

    /** 当前选中的材料（按看板里的顺序，跳过已经不存在的）。 */
    private List<Board.Row> selectedRows() {
        return this.selectedRows(Integer.MAX_VALUE);
    }

    private List<Board.Row> selectedRows(int limit) {
        List<Board.Row> selected = new ArrayList<>();
        java.util.LinkedHashSet<String> selection = this.selection();
        if (selection.isEmpty()) {
            return selected;
        }
        for (Board.Row row : this.currentRows()) {
            if (selection.contains(row.id())) {
                selected.add(row);
                if (selected.size() == limit) break;
            }
        }
        return selected;
    }

    private Board.Row singleSelectedRow() {
        List<Board.Row> rows = this.selectedRows();
        return rows.size() == 1 ? rows.get(0) : null;
    }

    private String myName() {
        return this.mc.player == null ? "" : this.mc.player.getName().getString();
    }

    /** 物品堆叠上限，算「还差几盒」用。 */
    private int maxStackSize(String itemId) {
        Item item = ItemIds.item(itemId);
        if (item == null) {
            return 64;
        }
        try {
            return Math.max(1, new ItemStack(item).getMaxStackSize());
        } catch (Throwable t) {
            return 64;
        }
    }

    // ------------------------------------------------------------------
    // 布局
    // ------------------------------------------------------------------

    private int contentWidth() {
        return Math.min(470, this.getScreenWidth() - 16);
    }

    private int contentLeft() {
        return Math.max(6, (this.getScreenWidth() - this.contentWidth()) / 2);
    }

    private int infoLines(Board board) {
        return INFO_LINES + (board.fillRows.isEmpty() ? 0 : 1) + (NetRoute.serverAvailable() ? 0 : 1);
    }

    // 小窗口优先留出可操作的列表空间，此时材料总数与任务名共用一行。
    private boolean separateKindLine(Board board) {
        return !board.isEmpty() && this.panelBottom() - INFO_TOP
                - (this.infoLines(board) + 1) * INFO_LINE_HEIGHT - 6 >= 40;
    }

    private int panelTop() {
        Board board = BoardCache.board();
        int lines = this.infoLines(board) + (this.separateKindLine(board) ? 1 : 0);
        return INFO_TOP + lines * INFO_LINE_HEIGHT + 6;
    }

    private int panelBottom() {
        return this.getScreenHeight() - 10;
    }

    private int itemPanelLeft() {
        return this.contentLeft() + TASK_PANEL_WIDTH + GAP;
    }

    private int itemPanelWidth() {
        return this.contentWidth() - TASK_PANEL_WIDTH - GAP;
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    @Override
    protected void drawPanel(GuiContext ctx, int mouseX, int mouseY) {
        this.syncTaskPage();
        Font font = this.mc.font;
        Board board = BoardCache.board();
        TaskList tasks = BoardCache.tasks();
        int left = this.contentLeft();
        int width = this.contentWidth();

        this.drawInfo(ctx, font, left, board, tasks);

        int top = this.panelTop();
        int bottom = this.panelBottom();
        if (bottom - top < 40) {
            return;
        }
        this.drawTaskPanel(ctx, font, left, top, TASK_PANEL_WIDTH, bottom - top, mouseX, mouseY);
        this.drawItemPanel(ctx, font, this.itemPanelLeft(), top, this.itemPanelWidth(), bottom - top,
                board, mouseX, mouseY);
    }

    private void drawInfo(GuiContext ctx, Font font, int left, Board board, TaskList tasks) {
        int y = INFO_TOP;
        String mine = this.myName();

        // 本模组只支持「服务端也装」的模式，没装就直接说清楚
        if (!NetRoute.serverAvailable()) {
            this.line(ctx, font, left, y,
                    "⚠ 服务器没有安装本模组：功能不可用（清点箱子、认领、同步都需要服务端版）",
                    0xFFFF6A6A);
            y += INFO_LINE_HEIGHT;
        }

        String name = board.name == null || board.name.isBlank() ? "（未选中任务）" : board.name;
        String file = board.fileName == null || board.fileName.isBlank() ? "" : "　文件：" + board.fileName;
        String editor = board.editor == null || board.editor.isBlank() ? "" : "　最近修改：" + board.editor;
        Board.KindCounts kinds = BoardCache.kinds(board);
        boolean separate = this.separateKindLine(board);
        String total = "共需 " + ItemIds.count(kinds.total()) + " 种材料";
        String remaining = "还缺 " + ItemIds.count(kinds.missing()) + " 种";
        String prefix = separate || board.isEmpty() ? "" : total + "　" + remaining + "　";
        this.line(ctx, font, left, y, prefix + "任务：" + (board.id.isBlank() ? "" : "×" + board.multiplier + "  ") + name + file + editor + "　（共 " + tasks.tasks.size() + " 份）",
                board.name == null || board.name.isBlank() ? COLOR_MUTED : COLOR_TEXT);
        y += INFO_LINE_HEIGHT;

        String box = board.hasBox
                ? shortDim(board.dim) + String.format("  %d,%d,%d ~ %d,%d,%d",
                board.box[0], board.box[1], board.box[2], board.box[3], board.box[4], board.box[5])
                : "（未框选：用 Litematica 选区框住箱子，按 " + Keybinds.displayRegionKey() + " 直接设为仓库）";
        if (board.hasBox && !board.boxLoaded) {
            box += "　（区块未加载，数字是上次的）";
        }
        this.line(ctx, font, left, y, "仓库：" + box, board.hasBox ? COLOR_TEXT : COLOR_MUTED);
        y += INFO_LINE_HEIGHT;

        if (separate) {
            String detail = "建筑 " + ItemIds.count(kinds.building()) + " 种";
            if (!board.fillRows.isEmpty()) detail += "　填充 " + ItemIds.count(kinds.fill()) + " 种";
            if (kinds.shared() > 0) detail += "　共用 " + ItemIds.count(kinds.shared()) + " 种";
            String summary = total + "　" + remaining + "　" + detail;
            if (font.width(summary) > this.contentWidth()) {
                summary = "共 " + kinds.total() + " 种　缺 " + kinds.missing()
                        + " 种　建筑 " + kinds.building() + " 种　填充 " + kinds.fill() + " 种";
            }
            this.line(ctx, font, left, y, summary, COLOR_ACCENT);
            y += INFO_LINE_HEIGHT;
        }

        String progress = String.format("建筑：%s　已备 %s / 需要 %s　还缺 %s%s",
                ItemIds.formatPercent(board.progress()),
                ItemIds.count(board.totalNeed() - board.totalMissing()),
                ItemIds.count(board.totalNeed()),
                ItemIds.count(board.totalMissing()),
                board.isEmpty() ? "" : (board.scanPercent < 100 ? "　（清点中 " + board.scanPercent + "%）" : ""));
        this.line(ctx, font, left, y, progress, board.totalMissing() == 0 ? COLOR_GOOD : COLOR_TEXT);
        y += INFO_LINE_HEIGHT;

        // 填充物是另一套：单独显示自己的缺口，不掺进上面的建筑材料进度
        if (!board.fillRows.isEmpty()) {
            String fillLine = String.format("填充：%s　已备 %s / 需要 %s　还缺 %s",
                    ItemIds.formatPercent(board.fillProgress()),
                    ItemIds.count(board.fillTotalNeed() - board.fillTotalMissing()),
                    ItemIds.count(board.fillTotalNeed()),
                    ItemIds.count(board.fillTotalMissing()));
            this.line(ctx, font, left, y, fillLine,
                    board.fillTotalMissing() == 0 ? COLOR_GOOD : COLOR_MUTED);
            y += INFO_LINE_HEIGHT;
        }

        String claimLine;
        // 信息栏只需要头四项的名称。大批量全选时避免每帧复制整份选择。
        List<Board.Row> selectedRows = this.selectedRows(4);
        if (selectedRows.isEmpty()) {
            claimLine = "认领：在右边点材料（可多选），下面的按钮会对所有选中项生效";
        } else if (selectedRows.size() == 1) {
            Board.Row selected = selectedRows.get(0);
            String names = selected.claims().isEmpty()
                    ? "还没人认领"
                    : ClaimText.inline(selected.claims(), 6, selected.id());
            claimLine = String.format("认领：%s　%s　共 %s　无人认领 %s",
                    ItemIds.displayName(selected.id()),
                    names,
                    MaterialAmounts.count(selected.id(), selected.claimTotal()),
                    MaterialAmounts.count(selected.id(), selected.unclaimedMissing()));
        } else {
            StringBuilder names = new StringBuilder();
            int listed = 0;
            for (Board.Row row : selectedRows) {
                if (listed > 0) {
                    names.append("、");
                }
                names.append(ItemIds.displayName(row.id()));
                listed++;
            }
            if (this.selection().size() > listed) names.append(" 等");
            claimLine = String.format("认领：已选 %s 项（%s）　按钮会作用到全部选中项",
                    ItemIds.count(this.selection().size()), names);
        }
        this.line(ctx, font, left, y, claimLine, selectedRows.isEmpty() ? COLOR_MUTED : COLOR_ACCENT);
        y += INFO_LINE_HEIGHT;

        int age = BoardCache.ageSeconds();
        String state = "状态：" + (age < 0 ? "还没收到数据" : age + " 秒前更新");
        if (!this.status.isBlank()) {
            state += "　" + this.status;
        }
        this.line(ctx, font, left, y, state, COLOR_MUTED);
    }

    private void drawTaskPanel(GuiContext ctx, Font font, int x, int y, int width, int height,
                               int mouseX, int mouseY) {
        ctx.fill(x, y, x + width, y + height, COLOR_PANEL_BG);
        ctx.outline(x, y, width, height, COLOR_PANEL_BORDER);

        List<TaskList.Summary> tasks = BoardCache.tasks().tasks;
        if (tasks.isEmpty()) {
            this.line(ctx, font, x + 5, y + 6, "还没有任务", COLOR_MUTED);
            return;
        }

        int area = height - 4;
        int contentHeight = tasks.size() * TASK_ROW_HEIGHT;
        this.taskScroll = Math.max(0, Math.min(this.taskScroll, Math.max(0, contentHeight - area)));

        String selectedId = BoardCache.selectedId();
        ctx.enableScissor(x + 1, y + 1, x + width - 1, y + height - 1);
        int rowY = y + 2 - this.taskScroll;
        for (TaskList.Summary task : tasks) {
            if (rowY + TASK_ROW_HEIGHT >= y && rowY <= y + height) {
                boolean selected = task.id() != null && task.id().equals(selectedId);
                if (selected) {
                    ctx.fill(x + 1, rowY, x + width - 1, rowY + TASK_ROW_HEIGHT, COLOR_ROW_SELECTED);
                } else if (mouseX >= x && mouseX <= x + width
                        && mouseY >= rowY && mouseY < rowY + TASK_ROW_HEIGHT) {
                    ctx.fill(x + 1, rowY, x + width - 1, rowY + TASK_ROW_HEIGHT, COLOR_ROW_HOVER);
                }
                String label = task.name() == null || task.name().isBlank() ? "未命名" : task.name();
                if (task.multiplier() > 1) label = "×" + task.multiplier() + " " + label;
                String pct = "建 " + ItemIds.formatPercent(task.buildProgress());
                int pctWidth = font.width(pct);
                ctx.drawString(font, font.plainSubstrByWidth(label, width - 12 - pctWidth),
                        x + 5, rowY + 2, selected ? COLOR_TEXT : COLOR_MUTED, false);
                ctx.drawString(font, pct, x + width - 4 - pctWidth, rowY + 2,
                        task.missing() == task.fillMissing() ? COLOR_GOOD : COLOR_MUTED, false);
                String taskFile = task.fileName();
                int fileWidth = width - 10;
                if (task.fillNeed() > 0) {
                    String fill = "填 " + ItemIds.formatPercent(task.fillProgress());
                    fileWidth -= font.width(fill) + 4;
                    ctx.drawString(font, fill, x + width - 4 - font.width(fill), rowY + 12,
                            task.fillMissing() == 0 ? COLOR_GOOD : COLOR_MUTED, false);
                }
                if (taskFile != null && !taskFile.isBlank()) {
                    ctx.drawString(font, font.plainSubstrByWidth(taskFile, Math.max(0, fileWidth)),
                            x + 5, rowY + 12, COLOR_CLAIM, false);
                }
            }
            rowY += TASK_ROW_HEIGHT;
        }
        ctx.disableScissor();
    }

    private void drawItemPanel(GuiContext ctx, Font font, int x, int y, int width, int height,
                               Board board, int mouseX, int mouseY) {
        ctx.fill(x, y, x + width, y + height, COLOR_PANEL_BG);
        ctx.outline(x, y, width, height, COLOR_PANEL_BORDER);

        List<Board.Row> rows = this.currentRows();
        if (rows.isEmpty()) {
            this.barHeight = 0;
            this.scrollDragging = false;
            this.line(ctx, font, x + 5, y + 6,
                    this.containerView
                            ? "这份任务还没有容器填充物"
                            : (board.name == null || board.name.isBlank()
                            ? "左边选一份任务，或点「从投影建任务」"
                            : "这份任务还没有材料清单"),
                    COLOR_MUTED);
            return;
        }

        int area = height - 4;
        int contentHeight = rows.size() * ITEM_ROW_HEIGHT;
        int scroll = this.scrolls.set(this.containerView, this.scrolls.get(this.containerView), contentHeight - area);
        String mine = this.myName();
        Board.Row hovered = null;
        // 正在框选时，先把「会被框到」的行标出来
        int[] bandRange = this.bandSelecting
                ? RowBand.range(this.bandStartY, this.bandCurrentY, y, scroll,
                ITEM_ROW_HEIGHT, rows.size())
                : new int[]{-1, -1};
        ctx.enableScissor(x + 1, y + 1, x + width - 1, y + height - 1);
        int firstRow = Math.max(0, scroll / ITEM_ROW_HEIGHT - 1);
        int rowY = y + 2 + firstRow * ITEM_ROW_HEIGHT - scroll;
        for (int rowIndex = firstRow; rowIndex < rows.size() && rowY <= y + height; rowIndex++) {
            Board.Row row = rows.get(rowIndex);
            if (rowY + ITEM_ROW_HEIGHT >= y && rowY <= y + height) {
                boolean selected = this.selection().contains(row.id());
                boolean inBand = RowBand.covers(bandRange, rowIndex);
                boolean hovering = mouseX >= x && mouseX <= x + width
                        && mouseY >= rowY && mouseY < rowY + ITEM_ROW_HEIGHT;
                if (selected) {
                    ctx.fill(x + 1, rowY, x + width - 1, rowY + ITEM_ROW_HEIGHT, COLOR_ROW_SELECTED);
                } else if (inBand) {
                    ctx.fill(x + 1, rowY, x + width - 1, rowY + ITEM_ROW_HEIGHT, COLOR_ROW_BAND);
                } else if (hovering) {
                    ctx.fill(x + 1, rowY, x + width - 1, rowY + ITEM_ROW_HEIGHT, COLOR_ROW_HOVER);
                }
                if (hovering) {
                    hovered = row;
                }
                this.drawItemRow(ctx, font, x, rowY, width, row, mine);
            }
            rowY += ITEM_ROW_HEIGHT;
        }
        ctx.disableScissor();

        // 橡皮筋本体
        if (this.bandSelecting) {
            int bandTop = Math.max(y + 1, Math.min(this.bandStartY, this.bandCurrentY));
            int bandBottom = Math.min(y + height - 1, Math.max(this.bandStartY, this.bandCurrentY));
            if (bandBottom > bandTop) {
                ctx.fill(x + 1, bandTop, x + width - 1, bandBottom, 0x30FFD479);
                ctx.outline(x + 1, bandTop, width - 2, bandBottom - bandTop, COLOR_ACCENT);
            }
        }

        if (hovered != null) {
            this.drawItemTooltip(ctx, mouseX, mouseY, hovered);
        }

        if (contentHeight > area) {
            int barHeight = Math.min(area, Math.max(12, area * area / contentHeight));
            int barY = y + 2 + (int) ((long) (area - barHeight) * scroll
                    / Math.max(1, contentHeight - area));
            this.barLeft = x + width - 6;
            this.barRight = x + width - 1;
            this.barTop = barY;
            this.barHeight = barHeight;
            this.trackTop = y + 2;
            this.trackHeight = area;
            this.scrollRange = Math.max(0, contentHeight - area);
            ctx.fill(this.barLeft, this.barTop, this.barRight, this.barTop + this.barHeight, 0xFFAAAAAA);
        } else {
            this.barHeight = 0;
        }
    }

    /** 图标：普通物品图标（填充物由服务端下发，客户端不再还原 NBT）。 */
    private ItemStack iconFor(String itemId, Item item) {
        ItemStack sample = this.fillIcon(itemId);
        if (sample != null && !sample.isEmpty()) {
            return sample;
        }
        return item == null ? ItemStack.EMPTY : new ItemStack(item);
    }

    /** 行的显示名：填充物带内容物时写成「潜影盒（木头）」。 */
    private String rowDisplayName(String itemId) {
        String base = cn.materialstockpile.util.ItemSignature.baseId(itemId);
        String name = ItemIds.displayName(base);
        String suffix = this.variantSuffix(itemId);
        return suffix.isEmpty() ? name : name + "（" + suffix + "）";
    }

    /** 品种键的内容物简称：取样本里第一件东西的名字；空盒子/没有样本返回空串。 */
    private String variantSuffix(String itemId) {
        if (!cn.materialstockpile.util.ItemSignature.hasVariant(itemId)) {
            return "";
        }
        ItemStack sample = this.fillIcon(itemId);
        if (sample == null || sample.isEmpty()) {
            return "";
        }
        try {
            net.minecraft.world.item.component.ItemContainerContents contents =
                    sample.get(net.minecraft.core.component.DataComponents.CONTAINER);
            if (contents == null) {
                return "";
            }
            for (net.minecraft.world.item.ItemStackTemplate template : contents.nonEmptyItems()) {
                if (template == null) {
                    continue;
                }
                return ItemIds.displayName(net.minecraft.core.registries.BuiltInRegistries.ITEM
                        .getKey(template.item().value()).toString());
            }
        } catch (Throwable ignored) {
            // 拿不到就不写后缀
        }
        return "";
    }

    /** 取服务端样本还原出来的图标（按任务缓存；没有就返回 null）。 */
    private ItemStack fillIcon(String itemId) {
        if (!this.containerView) {
            return null;
        }
        Board board = BoardCache.board();
        String taskId = board.id + "|" + board.fillSamples.hashCode();
        if (!taskId.equals(this.fillIconsFor)) {
            this.fillIconsFor = taskId;
            this.fillIcons = parseFillIcons(board);
        }
        return this.fillIcons.get(itemId);
    }

    /** 把服务端下发的 SNBT 样本解析成物品栈（带内容物，原版就能画出装满的潜影盒）。 */
    private static java.util.Map<String, ItemStack> parseFillIcons(Board board) {
        java.util.Map<String, ItemStack> icons = new java.util.HashMap<>();
        if (board.fillSamples.isEmpty()) {
            return icons;
        }
        net.minecraft.core.RegistryAccess registries = null;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.level != null) {
                registries = mc.level.registryAccess();
            }
        } catch (Throwable ignored) {
            // 没世界就只能画普通图标
        }
        for (java.util.Map.Entry<String, String> entry : board.fillSamples.entrySet()) {
            try {
                net.minecraft.nbt.CompoundTag tag =
                        net.minecraft.nbt.TagParser.parseCompoundFully(entry.getValue());
                if (registries == null) {
                    continue;
                }
                com.mojang.serialization.DynamicOps<net.minecraft.nbt.Tag> ops =
                        net.minecraft.resources.RegistryOps.create(
                                net.minecraft.nbt.NbtOps.INSTANCE, registries);
                ItemStack stack = ItemStack.CODEC.parse(ops, tag).result().orElse(ItemStack.EMPTY);
                if (!stack.isEmpty()) {
                    icons.put(entry.getKey(), stack);
                }
            } catch (Throwable ignored) {
                // 坏样本就当没有
            }
        }
        return icons;
    }

    private void drawItemRow(GuiContext ctx, Font font, int x, int rowY, int width, Board.Row row, String mine) {
        Item item = ItemIds.item(row.id());
        ItemStack icon = this.iconFor(row.id(), item);
        if (!icon.isEmpty()) {
            ctx.renderItem(icon, x + 3, rowY);
        }

        int rightEdge = x + width - 6;
        boolean ignored = this.ignoredInMode(row.id());
        String missingText = ignored ? "已忽略"
                : (row.done() ? "✓" : "缺 " + MaterialAmounts.count(row.id(), row.missing()));
        int missingWidth = font.width(missingText);
        ctx.drawString(font, missingText, rightEdge - missingWidth, rowY + 4,
                ignored ? COLOR_MUTED : (row.done() ? COLOR_GOOD : COLOR_BAD), false);

        String countText = ItemIds.count(row.got()) + "/" + MaterialAmounts.count(row.id(), row.need());
        int countWidth = font.width(countText);
        int countX = rightEdge - missingWidth - 10 - countWidth;
        ctx.drawString(font, countText, countX, rowY + 4, COLOR_MUTED, false);

        // 名字 + 认领人名字（我认领过的行前面打星）
        int nameStart = x + 16;
        int area = countX - 8 - nameStart;
        if (area <= 30) {
            return;
        }
        String prefix = row.claimBy(mine) > 0 ? "★ " : (row.claimTotal() > 0 ? "☆ " : "");
        String nameText = prefix + this.rowDisplayName(row.id());

        String claimers = ClaimText.inline(row.claims(), 3, row.id());
        int claimersWidth = claimers.isEmpty()
                ? 0
                : Math.min(font.width(claimers), (int) (area * 0.6));
        int nameWidth = Math.max(24, area - (claimersWidth > 0 ? claimersWidth + 6 : 0));

        ctx.drawString(font, font.plainSubstrByWidth(nameText, nameWidth), nameStart, rowY + 4,
                row.done() ? COLOR_GOOD : COLOR_TEXT, false);
        if (claimersWidth > 0) {
            ctx.drawString(font, font.plainSubstrByWidth(claimers, claimersWidth),
                    nameStart + nameWidth + 6, rowY + 4, COLOR_CLAIM, false);
        }
    }

    /** 悬停显示完整认领明细（列表里放不下的名字在这儿能看全）。 */
    private void drawItemTooltip(GuiContext ctx, int mouseX, int mouseY, Board.Row row) {
        List<String> lines = new ArrayList<>();
        lines.add(ItemIds.displayName(row.id()));
        if (ClientConfig.get().countCarried) {
            lines.add("仓库分配 " + MaterialAmounts.count(row.id(), row.stored())
                    + "　背包计入 " + MaterialAmounts.count(row.id(), row.carried()));
        }
        int factor = BoardCache.board().multiplier;
        if (factor > 1) lines.add("单份 " + MaterialAmounts.count(row.id(), row.need() / factor) + " × " + factor);
        lines.add(String.format("需求 %s　已备 %s　还缺 %s",
                MaterialAmounts.count(row.id(), row.need()), MaterialAmounts.count(row.id(), row.got()), MaterialAmounts.count(row.id(), row.missing())));
        if (!MaterialAmounts.isBucket(row.id())) {
            int stackSize = this.maxStackSize(row.id());
            lines.add("还差 " + BoxMath.format(row.missing(), stackSize)
                    + "（一盒 27 格 × 堆叠 " + stackSize + "）");
        }
        if (row.claims().isEmpty()) {
            lines.add("还没人认领");
        } else {
            lines.add("认领明细：");
            lines.addAll(ClaimText.lines(row.claims(), row.id()));
            lines.add("认领合计 " + MaterialAmounts.count(row.id(), row.claimTotal())
                    + "　无人认领 " + MaterialAmounts.count(row.id(), row.unclaimedMissing()));
        }
        RenderUtils.drawHoverText(ctx, mouseX, mouseY, lines);
    }

    private void line(GuiContext ctx, Font font, int x, int y, String text, int color) {
        ctx.drawString(font, font.plainSubstrByWidth(text, this.contentWidth()), x, y, color, false);
    }

    private static String shortDim(String dim) {
        if (dim == null || dim.isBlank()) {
            return "?";
        }
        int colon = dim.indexOf(':');
        return colon >= 0 ? dim.substring(colon + 1) : dim;
    }

    // ------------------------------------------------------------------
    // 输入
    // ------------------------------------------------------------------

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        if (event.button() != 0) {
            return false;
        }
        int mx = (int) event.x();
        int my = (int) event.y();
        int top = this.panelTop();
        int bottom = this.panelBottom();
        if (my < top || my > bottom) {
            return false;
        }

        int left = this.contentLeft();
        if (mx >= left && mx <= left + TASK_PANEL_WIDTH) {
            this.clickTask(my - top);
            return true;
        }
        // 先看是不是点在滚动条上：点住就能拖
        if (this.barHeight > 0 && mx >= this.barLeft - 3 && mx <= this.barRight + 2
                && my >= this.trackTop && my <= this.trackTop + this.trackHeight) {
            this.scrollDragging = true;
            this.scrollDragStartY = my;
            if (my < this.barTop || my >= this.barTop + this.barHeight) {
                this.scrolls.set(this.containerView, ScrollBar.scrollForDrag(0,
                        my - this.trackTop - this.barHeight / 2, this.trackHeight, this.barHeight, this.scrollRange),
                        this.scrollRange);
            }
            this.scrollDragStartScroll = this.scrolls.get(this.containerView);
            return true;
        }
        int itemX = this.itemPanelLeft();
        if (mx >= itemX && mx <= itemX + this.itemPanelWidth()) {
            // Shift + 拖动 = 橡皮筋框选（在 mouseReleased 里落地）
            if (GuiBase.isShiftDown()) {
                this.bandSelecting = true;
                this.bandStartY = my;
                this.bandCurrentY = my;
                this.status = "拖动框选材料…";
                return true;
            }
            this.clickItem(my - top);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (this.scrollDragging) {
            this.scrolls.set(this.containerView, ScrollBar.scrollForDrag(this.scrollDragStartScroll,
                    (int) event.y() - this.scrollDragStartY, this.trackHeight,
                    this.barHeight, this.scrollRange), this.scrollRange);
            return true;
        }
        if (this.bandSelecting) {
            this.bandCurrentY = (int) event.y();
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (this.scrollDragging) {
            this.scrollDragging = false;
            return true;
        }
        if (this.bandSelecting) {
            this.bandSelecting = false;
            this.applyBandSelection();
            return true;
        }
        return super.mouseReleased(event);
    }

    /** 框选落地：把拖拽盖住的行都加进选择（已经在里面的不重复加）。 */
    private void applyBandSelection() {
        List<Board.Row> rows = this.currentRows();
        int scroll = this.scrolls.get(this.containerView);
        int[] range = RowBand.range(this.bandStartY, this.bandCurrentY,
                this.panelTop(), scroll,
                ITEM_ROW_HEIGHT, rows.size());
        java.util.LinkedHashSet<String> selection = this.selection();
        String mode = this.modeName();
        if (range[0] < 0) {
            this.status = "框选没有盖到" + mode;
            return;
        }
        int added = 0;
        for (int i = range[0]; i <= range[1]; i++) {
            String id = rows.get(i).id();
            if (selection.contains(id)) {
                continue;
            }
            selection.add(id);
            added++;
        }
        this.refreshSelectAllLabel();
        if (added > 0) {
            this.status = "框选加入 " + added + " 项" + mode + "（共选 " + selection.size() + " 项）";
        } else {
            this.status = "框选范围内都已经选中了（共选 " + selection.size() + " 项）";
        }
    }

    private void clickTask(int relativeY) {
        int index = (relativeY - 2 + this.taskScroll) / TASK_ROW_HEIGHT;
        List<TaskList.Summary> tasks = BoardCache.tasks().tasks;
        if (index < 0 || index >= tasks.size()) {
            return;
        }
        TaskList.Summary summary = tasks.get(index);
        if (summary.id() != null && !summary.id().equals(BoardCache.selectedId())) {
            BoardCache.select(summary.id());
            this.syncTaskPage();
            this.status = "已切换到「" + (summary.name().isBlank() ? "未命名" : summary.name()) + "」";
        }
    }

    private void clickItem(int relativeY) {
        List<Board.Row> rows = this.currentRows();
        int scroll = this.scrolls.get(this.containerView);
        int index = (relativeY - 2 + scroll) / ITEM_ROW_HEIGHT;
        if (index < 0 || index >= rows.size()) {
            return;
        }
        Board.Row row = rows.get(index);
        java.util.LinkedHashSet<String> selection = this.selection();
        // 点一下加入选择，再点一下移出——多选就是这么来的
        if (!selection.remove(row.id())) {
            selection.add(row.id());
        }
        this.refreshSelectAllLabel();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0.0D) {
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        int top = this.panelTop();
        int bottom = this.panelBottom();
        if (mouseY < top || mouseY > bottom) {
            return false;
        }
        int left = this.contentLeft();
        if (mouseX >= left && mouseX <= left + TASK_PANEL_WIDTH) {
            this.taskScroll = Math.max(0, this.taskScroll - (int) Math.round(scrollY * TASK_ROW_HEIGHT * 2));
        } else if (mouseX >= this.itemPanelLeft()
                && mouseX <= this.itemPanelLeft() + this.itemPanelWidth()) {
            this.scrolls.set(this.containerView, this.scrolls.get(this.containerView)
                    - (int) Math.round(scrollY * ITEM_ROW_HEIGHT * 2), this.barHeight > 0 ? this.scrollRange : 0);
        } else {
            return false;
        }
        return true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
