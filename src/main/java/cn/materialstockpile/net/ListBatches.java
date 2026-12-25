package cn.materialstockpile.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 批量操作的传输计划。旧服单条报文只处理 64 条认领，新服支持长消息。 */
public final class ListBatches {
    private static final int LEGACY_CLAIMS = 64;

    private ListBatches() {}

    public static boolean supported(String op) {
        return ClientOps.CLAIM_BATCH.equals(op) || ClientOps.IGNORE.equals(op);
    }

    /** 按完整行切分。先检查整份计划，避免发现超长单行时已经发出一部分。 */
    public static List<String> plan(String json, boolean modern) {
        if (json == null || json.isBlank()) return List.of();
        int limit = modern ? MessageParts.REQUEST_BYTES : Payloads.MAX_JSON;
        if (modern && bytes(json) <= limit) return List.of(json);
        JsonObject request = JsonParser.parseString(json).getAsJsonObject();
        String op = request.get("op").getAsString();
        if (!supported(op)) return List.of();
        int maxRows = !modern && ClientOps.CLAIM_BATCH.equals(op) ? LEGACY_CLAIMS : Integer.MAX_VALUE;
        JsonArray rows = request.getAsJsonArray("items");
        if (rows == null || rows.isEmpty()) return List.of();
        if (rows.size() <= maxRows && bytes(json) <= limit) return List.of(json);

        List<String> messages = new ArrayList<>();
        JsonArray part = new JsonArray();
        request.add("items", part);
        int header = bytes(request.toString());
        int size = header;
        for (JsonElement row : rows) {
            int n = bytes(row.toString());
            if (n > limit - header) return List.of();
            if (part.size() >= maxRows || size + n + (part.isEmpty() ? 0 : 1) > limit) {
                messages.add(request.toString());
                part = new JsonArray();
                request.add("items", part);
                size = header;
            }
            size += n + (part.isEmpty() ? 0 : 1);
            part.add(row);
        }
        if (!part.isEmpty()) messages.add(request.toString());
        return messages;
    }

    private static int bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }
}
