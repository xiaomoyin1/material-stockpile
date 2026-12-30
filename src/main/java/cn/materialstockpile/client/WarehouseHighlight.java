package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.Board;
import cn.materialstockpile.net.ClientOps;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;

/** 仅在手动开启后枚举客户端已加载的仓库区块。渲染回调只读取不可变坐标。 */
public final class WarehouseHighlight {
    // 在客户端重新确认方块时创建包围盒，不在每一帧分配。
    record Outline(BlockPos pos, AABB bounds) {
        Outline(BlockPos pos) { this(pos, new AABB(pos).inflate(0.003)); }
    }

    private static volatile List<Outline> positions = List.of();
    private static Region active;
    private static ClientLevel level;
    private static Selection selection;
    private static long nonce;
    private static int waiting;
    // null 表示未过滤。等待响应时禁止回退到高亮整个区域。
    private static Map<Long, Set<BlockPos>> matches;
    private static int refreshIn;
    private static boolean registered;
    private static volatile boolean renderFailed;

    private WarehouseHighlight() {}

    record Selection(String id, boolean fill, Set<String> items) {
        Selection { items = Set.copyOf(items); }
        String page() { return fill ? ClientOps.LIST_FILL : ClientOps.LIST_BLOCK; }

        String request(long token) {
            JsonObject request = new JsonObject();
            request.addProperty("op", "locate");
            request.addProperty("id", id);
            request.addProperty("list", page());
            request.addProperty("nonce", token);
            JsonArray ids = new JsonArray();
            items.forEach(ids::add);
            request.add("items", ids);
            return request.toString();
        }

        boolean accepts(JsonObject reply, long token) {
            return reply.has("nonce") && reply.get("nonce").getAsLong() == token
                    && reply.has("id") && id.equals(reply.get("id").getAsString())
                    && reply.has("list") && page().equals(reply.get("list").getAsString());
        }
    }

    /** 关闭面板后保留本次勾选，选项变化时等待再次手动开启。 */
    public static void select(Board board, boolean fill, Set<String> ids) {
        Selection next = board.id.isBlank() || ids.isEmpty() ? null : new Selection(board.id, fill, ids);
        if (!java.util.Objects.equals(selection, next)) deactivate();
        selection = next;
    }

    static long chunkKey(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    public static final class Region {
        private final String id;
        private final String dim;
        private final int[] box;

        private final boolean fill;
        private final boolean separate;

        public Region(Board board) { this(board, false); }

        public Region(Board board, boolean fill) {
            this.fill = fill;
            this.separate = board.separateRegions();
            Board.Region region = board.region(fill);
            id = board.id;
            dim = region.dim();
            box = region.box().clone();
        }

        public boolean matches(Board board, String dimension) {
            return matches(board, dimension, fill);
        }

        public boolean matches(Board board, String dimension, boolean page) {
            if (page != fill || board.separateRegions() != separate) return false;
            Board.Region region = board.region(page);
            return region.hasBox() && !id.isBlank() && id.equals(board.id)
                    && dim.equals(dimension) && dim.equals(region.dim()) && Arrays.equals(box, region.box());
        }

        public boolean contains(int x, int y, int z) {
            return x >= box[0] && y >= box[1] && z >= box[2]
                    && x <= box[3] && y <= box[4] && z <= box[5];
        }

        Map<Long, Set<BlockPos>> index(JsonArray coords) {
            Map<Long, Set<BlockPos>> result = new HashMap<>();
            for (var entry : coords) {
                if (!entry.isJsonArray() || entry.getAsJsonArray().size() != 3) continue;
                var p = entry.getAsJsonArray();
                int x = p.get(0).getAsInt(), y = p.get(1).getAsInt(), z = p.get(2).getAsInt();
                if (contains(x, y, z)) {
                    result.computeIfAbsent(chunkKey(x >> 4, z >> 4), k -> new HashSet<>()).add(new BlockPos(x, y, z));
                }
            }
            return result;
        }
    }

    static void register() {
        if (registered) return;
        try {
            fi.dy.masa.malilib.event.RenderEventHandler.getInstance()
                    .registerWorldLastRenderer(new WarehouseRenderer());
            registered = true;
        } catch (RuntimeException | LinkageError error) {
            MaterialStockpile.LOGGER.warn("[备货板] 注册高亮绘制失败", error);
        }
    }

    static void clear() {
        deactivate();
        selection = null;
    }

    private static void deactivate() {
        positions = List.of();
        active = null;
        level = null;
        matches = null;
        waiting = 0;
        refreshIn = 0;
    }

    static String toggle(Minecraft mc, Board board) {
        if (active != null) {
            deactivate();
            return "已关闭备货箱子高亮";
        }
        if (!registered || renderFailed) return "高亮不可用，请检查 MaLiLib 版本";
        if (board.id.isBlank()) return "请先在备货板中选择任务";
        boolean fill = BoardCache.fillPageSelected();
        Board.Region region = board.region(fill);
        if (!region.hasBox()) return fill ? "请先设置容器仓库" : "请先设置建筑仓库";
        if (mc.level == null || !region.dim().equals(mc.level.dimension().identifier().toString())) {
            return "请到仓库所在维度再开启高亮";
        }
        if (selection != null && (!selection.id.equals(board.id) || selection.fill != fill)) selection = null;
        if (selection != null) {
            if (!board.supportsTracking) return "按材料高亮需要服务端更新到 2.45.0，清空选择可高亮整个仓库";
            if (!region.loaded() || region.scanPercent() < 100) return "仓库尚未完成清点，稍后再按高亮键";
        }
        active = new Region(board,fill);
        level = mc.level;
        refreshIn = 0;
        String label = board.separateRegions() ? (fill ? "容器仓库" : "建筑仓库") : "共享仓库";
        if (selection != null) {
            waiting = 200;
            if (!NetRoute.sendList(selection.request(++nonce))) {
                deactivate();
                return "无法发送高亮请求，请检查连接或减少勾选的材料";
            }
            return "正在" + label + "查找选中的 " + selection.items.size() + " 种材料";
        }
        tick(mc);
        return label + (positions.isEmpty() ? "高亮已开启，等待容器加载" : "已高亮 " + positions.size() + " 个容器方块");
    }

    /** 仅接受本次按键的回复。关闭、换页、换任务后到达的旧坐标不会重新开启高亮。 */
    public static void accept(JsonObject root) {
        if (waiting == 0 || selection == null || !selection.accepts(root, nonce)) return;
        Minecraft mc = Minecraft.getInstance();
        if (!valid(mc)) {
            clear();
            return;
        }
        try {
            if (root.has("error") && !root.get("error").getAsString().isBlank()) {
                deactivate();
                Keybinds.message(root.get("error").getAsString());
                return;
            }
            matches = active.index(root.getAsJsonArray("positions"));
        } catch (RuntimeException invalid) {
            deactivate();
            Keybinds.message("未收到有效的容器坐标，请重试");
            return;
        }
        waiting = 0;
        if (matches.isEmpty()) {
            deactivate();
            Keybinds.message("当前仓库没有找到所选材料");
            return;
        }
        tick(mc);
        Keybinds.message(positions.isEmpty() ? "匹配的容器尚未在客户端加载，请靠近仓库"
                : "已高亮 " + positions.size() + " 个匹配的容器方块，重新开关可刷新位置");
    }

    private static boolean valid(Minecraft mc) {
        return active != null && !renderFailed && mc.level != null && mc.level == level && mc.player != null
                && !ClientConfig.get().highlightKey.isBlank()
                && active.matches(BoardCache.board(), level.dimension().identifier().toString(), BoardCache.fillPageSelected());
    }

    static void tick(Minecraft mc) {
        if (active == null) return;
        if (!valid(mc)) {
            clear();
            return;
        }
        if (waiting > 0) {
            if (--waiting == 0) {
                deactivate();
                Keybinds.message("等待仓库高亮结果超时，请重试");
            }
            return;
        }
        if (--refreshIn > 0) return;
        refreshIn = 10;
        BlockPos center = mc.player.blockPosition();
        int cx = center.getX() >> 4, cz = center.getZ() >> 4;
        int radius = mc.options.getEffectiveRenderDistance() + 2;
        int[] b = active.box;
        int lastX = Math.min(b[3] >> 4, cx + radius);
        int lastZ = Math.min(b[5] >> 4, cz + radius);
        List<Outline> found = new ArrayList<>();
        for (int x = Math.max(b[0] >> 4, cx - radius); x <= lastX; x++) {
            for (int z = Math.max(b[2] >> 4, cz - radius); z <= lastZ; z++) {
                Set<BlockPos> selected = matches == null ? null : matches.get(chunkKey(x, z));
                if (matches != null && selected == null) continue;
                var chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                if (selected != null) {
                    var entities = chunk.getBlockEntities();
                    for (BlockPos p : selected) {
                        var entity = entities.get(p);
                        if (entity instanceof Container && !entity.isRemoved()) found.add(new Outline(p));
                    }
                    continue;
                }
                for (var entry : chunk.getBlockEntities().entrySet()) {
                    BlockPos p = entry.getKey();
                    if (active.contains(p.getX(), p.getY(), p.getZ())
                            && entry.getValue() instanceof Container && !entry.getValue().isRemoved()) {
                        found.add(new Outline(p.immutable()));
                    }
                }
            }
        }
        positions = List.copyOf(found);
    }

    static List<Outline> positions() {
        return positions;
    }

    static void drawFailed(Throwable error) {
        renderFailed = true;
        positions = List.of();
        MaterialStockpile.LOGGER.warn("[备货板] 高亮绘制失败，本次会话已停用高亮", error);
    }
}
