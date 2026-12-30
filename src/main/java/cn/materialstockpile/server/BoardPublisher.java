package cn.materialstockpile.server;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.net.BoardSync;
import cn.materialstockpile.net.TaskList;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** 服务端线程使用。每个正在查看的任务只保留一份快照，连接只记最后发出的版本号。 */
final class BoardPublisher {
    private final Map<UUID, Peer> peers = new HashMap<>();
    private final Map<TaskData, Frame> frames = new HashMap<>();
    private long sequence;
    private TaskList summaries;
    private String directory;
    private long directoryRevision;

    private static final class Peer {
        boolean delta;
        TaskData task;
        long revision, catalogue;
    }

    /** 扫描进度和区块状态也决定版本，不能只比较存货数量。 */
    private record Stamp(long version, int scan, int fillScan, boolean waiting, boolean fillWaiting) {
        static Stamp of(TaskData task) {
            if (task == null) return new Stamp(0, 100, 100, false, false);
            return new Stamp(task.version, StockpileScanner.percent(task), StockpileScanner.percent(task, true),
                    task.scan.waitingForChunk, task.fillScan.waitingForChunk);
        }
    }

    private static final class Frame {
        final Stamp stamp;
        final Board board;
        final long version, base;
        String patch, full;

        Frame(TaskData task, Stamp stamp, long version, Frame previous) {
            this.stamp = stamp;
            this.board = task == null ? new Board() : task.snapshot();
            this.version = version;
            this.base = previous == null ? 0 : previous.version;
            if (previous != null) patch = BoardSync.delta(previous.board, base, board, version);
        }

        String full() {
            if (full == null) full = BoardSync.full(board, version);
            return full;
        }
    }

    private Frame frame(TaskData task) {
        Stamp stamp = Stamp.of(task);
        Frame old = frames.get(task);
        if (old != null && old.stamp.equals(stamp)) return old;
        Frame next = new Frame(task, stamp, ++sequence, old);
        frames.put(task, next);
        return next;
    }

    void updateCatalogue(StockpileState state) {
        TaskList current = state.catalogue();
        if (summaries == null || !current.tasks.equals(summaries.tasks)) {
            summaries = current;
            directoryRevision = ++sequence;
            directory = "{\"rev\":" + directoryRevision + "," + current.toJson().substring(1);
        }
    }

    private boolean sendCatalogue(Peer peer, StockpileState state, Consumer<String> send) {
        if (directory == null) updateCatalogue(state);
        if (peer.catalogue == directoryRevision) return false;
        send.accept(directory);
        peer.catalogue = directoryRevision;
        return true;
    }

    /** 刚连入时旧客户端也能读带版本的完整报文。收到新握手后才用行补丁。 */
    void hello(UUID player, StockpileState state, TaskData task, JsonObject request, Consumer<String> send) {
        Peer peer = peers.computeIfAbsent(player, ignored -> new Peer());
        Frame active = frame(task);
        peer.delta = request != null && request.has("delta") && request.get("delta").getAsInt() == 1;
        peer.catalogue = peer.delta && request.has("catalogueRev") ? request.get("catalogueRev").getAsLong() : 0;
        boolean sent = sendCatalogue(peer, state, send);
        boolean current = peer.delta && request.has("id") && request.has("rev")
                && active.board.id.equals(request.get("id").getAsString())
                && active.version == request.get("rev").getAsLong();
        // 重新握手版本不符时直接发全量，避免依赖可能已丢失的中间包。
        if (!current) send.accept(active.full());
        else if (!sent) send.accept("{\"kind\":\"current\"}");
        peer.revision = active.version;
        peer.task = task;
    }

    void push(UUID player, StockpileState state, TaskData task, boolean detail, Consumer<String> send) {
        Peer peer = peers.computeIfAbsent(player, ignored -> new Peer());
        sendCatalogue(peer, state, send);
        if (!detail) return;
        Frame active = frame(task);
        if (peer.revision == active.version) return;
        send.accept(peer.delta && peer.task == task && peer.revision == active.base && active.patch != null
                ? active.patch : active.full());
        peer.task = task;
        peer.revision = active.version;
    }

    /** 显式切换任务后客户端已清空本地数据，一定下发完整快照。 */
    void select(UUID player, TaskData task, Consumer<String> send) {
        Peer peer = peers.computeIfAbsent(player, ignored -> new Peer());
        Frame active = frame(task);
        send.accept(active.full());
        peer.task = task;
        peer.revision = active.version;
        prune();
    }

    void disconnect(UUID player) {
        peers.remove(player);
        prune();
    }

    void prune() {
        var active = new HashSet<TaskData>();
        for (Peer peer : peers.values()) active.add(peer.task);
        frames.keySet().retainAll(active);
        // 大型整包与补丁只在一轮广播中复用。
        for (Frame frame : frames.values()) {
            if (frame.full != null && frame.full.length() > 512 * 1024) frame.full = null;
            if (frame.patch != null && frame.patch.length() > 512 * 1024) frame.patch = null;
        }
    }

    void clear() {
        peers.clear();
        frames.clear();
        summaries = null;
        directory = null;
    }
}
