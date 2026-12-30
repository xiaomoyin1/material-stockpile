package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import net.minecraft.client.Minecraft;

/** 只提示同一任务从已核实短缺到已核实入库的变化，初次同步和重连不补发。 */
public final class CompletionNotice {
    private static Board last;
    private static HudOrder.WarehouseStatus status;
    private static boolean waiting;

    private CompletionNotice() {}

    public static void tick(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null || !ClientConfig.get().completionNotice) {
            clear();
            return;
        }
        Board board = BoardCache.board();
        if (!BoardCache.selectedId().equals(board.id)) {
            clear();
            return;
        }
        if (update(board)) {
            String name = board.name == null || board.name.isBlank() ? "当前任务" : board.name;
            Keybinds.message("§a" + name + " 的材料已全部入库。");
        }
    }

    static HudOrder.WarehouseStatus statusFor(Board board) {
        return last == board ? status : HudOrder.warehouseStatus(board);
    }

    static boolean update(Board board) {
        if (board == null || board.id.isBlank() || board.isEmpty()) {
            clear();
            return false;
        }
        if (last == board) return false;
        if (last == null || !last.id.equals(board.id)) waiting = false;
        last = board;
        status = HudOrder.warehouseStatus(board);
        if (!status.hasDemand()) waiting = false;
        if (!status.verified()) return false;
        boolean completed = waiting && status.allReady();
        waiting = status.shortage();
        return completed;
    }

    public static void clear() {
        last = null;
        status = null;
        waiting = false;
    }
}
