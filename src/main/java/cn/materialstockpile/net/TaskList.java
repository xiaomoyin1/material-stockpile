package cn.materialstockpile.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;

/**
 * 任务目录：所有任务的概要（名字、进度、有没有框仓库、几个人认领）。
 *
 * <p>这份是广播给所有人的，体积小；具体材料清单走 {@link Board}，只发给选中它的人。
 */
public final class TaskList {
    public final List<Summary> tasks = new ArrayList<>();

    /** 一份任务的概要。 */
    public record Summary(String id, String name, String fileName, String editor, int items,
                          long need, long missing, int players, boolean hasBox, int multiplier, long fillNeed, long fillMissing) {
        public double buildProgress() {
            long build = need - fillNeed;
            return build <= 0 ? 1.0 : (double) (build - (missing - fillMissing)) / build;
        }

        public double fillProgress() {
            return fillNeed <= 0 ? 1.0 : (double) (fillNeed - fillMissing) / fillNeed;
        }

        public double progress() {
            if (this.need <= 0L) {
                return 1.0;
            }
            return Math.max(0.0, Math.min(1.0, (double) (this.need - this.missing) / (double) this.need));
        }
    }

    public Summary find(String id) {
        if (id == null) {
            return null;
        }
        for (Summary summary : this.tasks) {
            if (id.equals(summary.id())) {
                return summary;
            }
        }
        return null;
    }

    public boolean isEmpty() {
        return this.tasks.isEmpty();
    }

    public String toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("kind", "tasks");
        JsonArray array = new JsonArray();
        for (Summary summary : this.tasks) {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", summary.id());
            entry.addProperty("name", summary.name());
            entry.addProperty("file", summary.fileName() == null ? "" : summary.fileName());
            entry.addProperty("editor", summary.editor());
            entry.addProperty("items", summary.items());
            entry.addProperty("multiplier", summary.multiplier());
            entry.addProperty("need", summary.need());
            entry.addProperty("missing", summary.missing());
            entry.addProperty("fillNeed", summary.fillNeed());
            entry.addProperty("fillMissing", summary.fillMissing());
            entry.addProperty("players", summary.players());
            entry.addProperty("hasBox", summary.hasBox());
            array.add(entry);
        }
        root.add("tasks", array);
        return root.toString();
    }

    public static TaskList fromJson(String json) {
        TaskList list = new TaskList();
        if (json == null || json.isBlank()) {
            return list;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                return list;
            }
            JsonObject root = parsed.getAsJsonObject();
            if (!root.has("tasks") || !root.get("tasks").isJsonArray()) {
                return list;
            }
            for (JsonElement element : root.getAsJsonArray("tasks")) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject entry = element.getAsJsonObject();
                list.tasks.add(new Summary(
                        str(entry, "id"),
                        str(entry, "name"),
                        str(entry, "file"),
                        str(entry, "editor"),
                        (int) num(entry, "items"),
                        num(entry, "need"),
                        num(entry, "missing"),
                        (int) num(entry, "players"),
                        entry.has("hasBox") && entry.get("hasBox").getAsBoolean(),
                        Math.max(1, (int) num(entry, "multiplier")), num(entry, "fillNeed"), num(entry, "fillMissing")));
            }
        } catch (Throwable ignored) {
            // 坏报文当空目录
        }
        return list;
    }

    private static String str(JsonObject object, String key) {
        try {
            return object.has(key) ? object.get(key).getAsString() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static long num(JsonObject object, String key) {
        try {
            return object.has(key) ? object.get(key).getAsLong() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }
}
