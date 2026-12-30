package cn.materialstockpile.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 每份补丁只适用于同一任务的一份完整仓库快照。背包数据始终留在客户端。 */
public final class BoardSync {
    private BoardSync() {}

    public static String full(Board board, long revision) {
        JsonObject root = board.toJsonObject(true);
        root.addProperty("rev", revision);
        return root.toString();
    }

    /** 行增删、顺序变化或大量改动均直接回退到完整同步。 */
    public static String delta(Board before, long base, Board after, long revision) {
        if (!before.id.equals(after.id) || base <= 0 || revision <= base) return null;
        JsonObject result = new JsonObject();
        result.addProperty("kind", "delta");
        result.addProperty("id", after.id);
        result.addProperty("base", base);
        result.addProperty("rev", revision);
        Board changed = new Board();
        if (!compare(before.rows, after.rows, changed.rows, result, "at")
                || !compare(before.fillRows, after.fillRows, changed.fillRows, result, "fillAt")) return null;
        int count = changed.rows.size() + changed.fillRows.size();
        if (count > 0 && count * 2 > after.rows.size() + after.fillRows.size()) return null;
        JsonObject rows = changed.toJsonObject(true);
        if (!changed.rows.isEmpty()) result.add("items", rows.get("items"));
        if (!changed.fillRows.isEmpty()) result.add("fill", rows.get("fill"));

        JsonObject previous = before.toJsonObject(false);
        JsonObject fields = after.toJsonObject(false);
        // null 表示该字段已经移除，例如从分仓合并回共享仓。
        for (var entry : previous.entrySet()) {
            String key = entry.getKey();
            if (!fields.has(key)) fields.add(key, null);
            else if (Objects.equals(fields.get(key), entry.getValue())) fields.remove(key);
        }
        result.add("fields", fields);
        return result.toString();
    }

    private static boolean compare(List<Board.Row> oldRows, List<Board.Row> newRows, List<Board.Row> changed,
                                   JsonObject result, String key) {
        if (oldRows.size() != newRows.size()) return false;
        JsonArray at = new JsonArray();
        for (int i = 0; i < oldRows.size(); i++) {
            Board.Row a = oldRows.get(i), b = newRows.get(i);
            if (!a.id().equals(b.id())) return false;
            if (a.equals(b)) continue;
            changed.add(b);
            at.add(i);
        }
        if (!at.isEmpty()) result.add(key, at);
        return true;
    }

    /** 先构造新快照再交给客户端替换，非法或不连续的消息不能改写现有缓存。 */
    public static Board apply(Board original, long revision, JsonObject delta) {
        if (revision <= 0 || revision != delta.get("base").getAsLong()
                || revision >= delta.get("rev").getAsLong() || !original.id.equals(delta.get("id").getAsString())) {
            throw new IllegalArgumentException("看板版本不连续");
        }
        JsonObject data = original.toJsonObject(false);
        for (var entry : delta.getAsJsonObject("fields").entrySet()) {
            if (entry.getValue().isJsonNull()) data.remove(entry.getKey());
            else data.add(entry.getKey(), entry.getValue());
        }
        if (delta.has("items")) data.add("items", delta.get("items"));
        if (delta.has("fill")) data.add("fill", delta.get("fill"));
        Board updated = Board.fromJsonObject(data);
        if (!original.id.equals(updated.id)) throw new IllegalArgumentException("任务已切换");
        updated.rows = merge(original.rows, updated.rows, delta.getAsJsonArray("at"));
        updated.fillRows = merge(original.fillRows, updated.fillRows, delta.getAsJsonArray("fillAt"));
        return updated;
    }

    private static List<Board.Row> merge(List<Board.Row> source, List<Board.Row> changes, JsonArray at) {
        if (at == null && changes.isEmpty()) return source;
        if (at == null || at.size() != changes.size()) throw new IllegalArgumentException("缺少材料行");
        List<Board.Row> rows = new ArrayList<>(source);
        int last = -1;
        for (int j = 0; j < at.size(); j++) {
            int i = at.get(j).getAsInt();
            if (i <= last || i >= rows.size()) throw new IllegalArgumentException("材料行号无效");
            Board.Row changed = changes.get(j);
            if (!rows.get(i).id().equals(changed.id())) throw new IllegalArgumentException("材料行不匹配");
            rows.set(i, changed);
            last = i;
        }
        return rows;
    }
}
