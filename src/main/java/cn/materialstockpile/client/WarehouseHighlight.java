package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.Board;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** 仅在手动开启后枚举客户端已加载的仓库区块。渲染回调只读取不可变坐标。 */
public final class WarehouseHighlight {
    private static volatile List<BlockPos> positions = List.of();
    private static Region active;
    private static ClientLevel level;
    private static int refreshIn;
    private static boolean registered;
    private static volatile boolean renderFailed;

    private WarehouseHighlight() {}

    public static final class Region {
        private final String id;
        private final String dim;
        private final int[] box;

        public Region(Board board) {
            id = board.id;
            dim = board.dim;
            box = board.box.clone();
        }

        public boolean matches(Board board, String dimension) {
            return board.hasBox && !id.isBlank() && id.equals(board.id)
                    && dim.equals(dimension) && dim.equals(board.dim) && Arrays.equals(box, board.box);
        }

        public boolean contains(int x, int y, int z) {
            return x >= box[0] && y >= box[1] && z >= box[2]
                    && x <= box[3] && y <= box[4] && z <= box[5];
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
        positions = List.of();
        active = null;
        level = null;
        refreshIn = 0;
    }

    static String toggle(Minecraft mc, Board board) {
        if (active != null) {
            clear();
            return "已关闭备货箱子高亮";
        }
        if (!registered || renderFailed) return "高亮不可用，请检查 MaLiLib 版本";
        if (board.id.isBlank()) return "请先在备货板中选择任务";
        if (!board.hasBox) return "请先为当前任务框选仓库";
        if (mc.level == null || !board.dim.equals(mc.level.dimension().identifier().toString())) {
            return "请到仓库所在维度再开启高亮";
        }
        active = new Region(board);
        level = mc.level;
        refreshIn = 0;
        tick(mc);
        return positions.isEmpty() ? "高亮已开启，等待附近的仓库容器加载"
                : "高亮已开启，已标出 " + positions.size() + " 个容器方块";
    }

    static void tick(Minecraft mc) {
        if (active == null) return;
        if (renderFailed || mc.level == null || mc.level != level || mc.player == null
                || ClientConfig.get().highlightKey.isBlank()
                || !active.matches(BoardCache.board(), level.dimension().identifier().toString())) {
            clear();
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
        List<BlockPos> found = new ArrayList<>();
        for (int x = Math.max(b[0] >> 4, cx - radius); x <= lastX; x++) {
            for (int z = Math.max(b[2] >> 4, cz - radius); z <= lastZ; z++) {
                var chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                for (var entry : chunk.getBlockEntities().entrySet()) {
                    BlockPos p = entry.getKey();
                    if (active.contains(p.getX(), p.getY(), p.getZ())
                            && entry.getValue() instanceof Container && !entry.getValue().isRemoved()) {
                        found.add(p.immutable());
                    }
                }
            }
        }
        positions = List.copyOf(found);
    }

    static List<BlockPos> positions() {
        return positions;
    }

    static void drawFailed(Throwable error) {
        renderFailed = true;
        positions = List.of();
        MaterialStockpile.LOGGER.warn("[备货板] 高亮绘制失败，本次会话已停用高亮", error);
    }
}
