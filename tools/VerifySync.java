package cn.materialstockpile.server;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.net.BoardSync;
import cn.materialstockpile.net.ClientOps;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 以 26.x local.jar 和对应 classpath.txt 为类路径运行。只使用临时存档。 */
public final class VerifySync {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        System.out.println("[PASS] " + message);
    }

    private static JsonObject parse(String json) { return JsonParser.parseString(json).getAsJsonObject(); }

    private static void protocol() {
        var publisher = new BoardPublisher();
        var state = new StockpileState();
        TaskData task = state.ensureTask("warehouse");
        for (int i = 0; i < 6000; i++) {
            String id = "minecraft:material_" + i;
            task.required.put(id, 12);
            task.fillRequired.put(id, 8);
            task.setClaim("block", id, "Player", 5);
            task.setClaim("fill", id, "Player", 3);
        }
        var player = UUID.randomUUID();
        var legacy = UUID.randomUUID();
        List<String> out = new ArrayList<>();
        publisher.hello(player, state, task, null, out::add);
        check(out.size() == 2 && out.get(1).length() > 512 * 1024, "full initial directory + 12000 claimed rows");
        long directory = parse(out.get(0)).get("rev").getAsLong();
        long revision = parse(out.get(1)).get("rev").getAsLong();
        Board before = Board.fromJson(out.get(1));
        int bytes = out.get(1).length();
        var hello = parse(ClientOps.hello(task.id, revision, directory));
        out.clear();
        publisher.hello(player, state, task, hello, out::add);
        check(out.size() == 1 && out.getFirst().equals("{\"kind\":\"current\"}"), "idle heartbeat, no catalogue or board");
        publisher.hello(legacy, state, task, parse("{\"op\":\"hello\"}"), ignored -> {});
        out.clear();
        task.setClaim("fill", "minecraft:material_5999", "Player", 4);
        publisher.updateCatalogue(state);
        publisher.push(player, state, task, true, out::add);
        check(out.size() == 1 && out.getFirst().length() < 250,
                "single changed row: " + out.getFirst().length() + " bytes vs " + bytes + " bytes");
        var delta = parse(out.getFirst());
        Board updated = BoardSync.apply(before, revision, delta);
        check(updated.toJson().equals(task.snapshot().toJson()) && before.fillRows.getLast().claimBy("Player") == 3,
                "patched snapshot equals server and input was not mutated");
        out.clear();
        publisher.push(legacy, state, task, true, out::add);
        check(out.size() == 1 && "board".equals(parse(out.getFirst()).get("kind").getAsString()),
                "legacy peers continue receiving full boards");
        out.clear();
        publisher.push(player, state, task, true, out::add);
        check(out.isEmpty(), "unchanged refresh suppressed");
        publisher.hello(player, state, task, hello, out::add);
        check(out.size() == 1 && out.getFirst().length() > 512 * 1024, "lost packet gets a full repair");
        out.clear();
        task.scan.waitingForChunk = true;
        publisher.push(player, state, task, true, out::add);
        var status = parse(out.getFirst());
        check(out.size() == 1 && !status.has("items") && !status.has("fill")
                && !BoardSync.apply(updated, delta.get("rev").getAsLong(), status).boxLoaded,
                "status-only patch even when task version did not change");
        out.clear();
        publisher.select(player, task, out::add);
        check(out.size() == 1 && out.getFirst().length() > 512 * 1024, "explicit reselect restores cleared client");
        var reduced = task.snapshot();
        reduced.rows.removeLast();
        check(BoardSync.delta(updated, 3, reduced, 4) == null, "row removal requires a complete replacement");
        state.removeTask(task.id);
        publisher.updateCatalogue(state);
        out.clear();
        publisher.push(player, state, null, true, out::add);
        check(out.size() == 2 && Board.fromJson(out.getLast()).isEmpty(), "deleting the last task clears the client");
        publisher.disconnect(player);
        publisher.clear();
    }

    private static void persistence(Path dir) throws Exception {
        Path main = dir.resolve("material_stockpile.json");
        Path sidecar = dir.resolve("material_stockpile.selections.json");
        var state = new StockpileState();
        state.ensureTask("a").required.put("minecraft:stone", 8);
        state.ensureTask("b").required.put("minecraft:stick", 4);
        state.select("Alex", "a");
        state.saveFile(main);
        String initial = Files.readString(main);
        for (int i = 0; i < 100; i++) state.select("Alex", (i & 1) == 0 ? "a" : "b");
        check(!Files.exists(sidecar) && initial.equals(Files.readString(main)), "100 switches without an immediate disk write");
        state.flushFile(main);
        check(Files.exists(sidecar) && initial.equals(Files.readString(main)), "only the small selection file was changed");
        var reload = new StockpileState();
        reload.loadFile(main);
        check("b".equals(reload.selectedTask("Alex").id), "latest choice survives restart");
        reload.select("Alex", "a");
        reload.saveFile(main);
        var saved = new StockpileState();
        saved.loadFile(main);
        check("a".equals(saved.selectedTask("Alex").id), "stale sidecar cannot overwrite newer full save");
        saved.removeTask("b");
        saved.saveFile(main);
        var deleted = new StockpileState();
        deleted.loadFile(main);
        check(deleted.task("b") == null && !deleted.playerSelection.containsValue("b"), "deleted task stays deleted");
        try (var files = Files.list(dir)) {
            check(files.noneMatch(p -> p.toString().endsWith(".tmp")), "no temporary files after save");
        }
        TaskData guarded = deleted.task("a");
        UUID owner = UUID.randomUUID();
        var original = guarded.snapshot();
        guarded.bindAndLock("block","minecraft:overworld",new int[]{1,2,3,4,5,6},owner,"Alex");
        var locked = guarded.snapshot();
        var delta = parse(BoardSync.delta(original, 1, locked, 2));
        var patched = BoardSync.apply(original,1,delta);
        check(patched.locked(false) && !patched.locked(true) && patched.lockOwner(false).equals("Alex")
                && !delta.has("items") && !delta.toString().contains(owner.toString()),"lock received without resending rows or exposing UUID");
        deleted.saveFile(main);
        var disk = new StockpileState();
        disk.loadFile(main);
        guarded = disk.task("a");
        check(guarded.hasLockedRegion() && !disk.removeTask("a") && guarded.lockOwner(false).equals("Alex"),
                "locked region restored from actual save file");
        var unlock = parse(ClientOps.lockRegion(patched,false,false));
        check(guarded.changeLock(unlock, owner, "Alex", false)==null && guarded.hasBox
                && !BoardSync.apply(patched,2,parse(BoardSync.delta(patched,2,guarded.snapshot(),3))).locked(false),
                "unlock patch clears owner while keeping region");
        Path orphan = dir.resolve("interrupted.tmp");
        Files.writeString(orphan, "{");
        var interrupted = new StockpileState();
        interrupted.loadFile(main);
        check(interrupted.tasks.size() == 1 && interrupted.task("a") != null, "incomplete replacement does not replace main file");
        Files.writeString(sidecar, "{");
        var damaged = new StockpileState();
        damaged.loadFile(main);
        check("a".equals(damaged.selectedTask("Alex").id), "malformed sidecar falls back to main file");
        Files.writeString(main, "{\"required\":{\"minecraft:stone\":3}}");
        var migrated = new StockpileState();
        migrated.loadFile(main);
        check(migrated.firstTask().required.get("minecraft:stone") == 3, "old single-task saves still migrate");
    }

    public static void main(String[] args) throws Exception {
        protocol();
        Path temp = Files.createTempDirectory(Path.of("."), "stockpile-sync-");
        try {
            persistence(temp);
        } finally {
            try (var files = Files.list(temp)) {
                for (Path file : files.toList()) Files.deleteIfExists(file);
            }
            Files.deleteIfExists(temp);
        }
    }
}
