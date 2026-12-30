package cn.materialstockpile.server;

import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 一页一个账本。只记已核实的交货。库存减少时新增团队缺口，不撤销个人交付。 */
final class DeliveryLedger {
    private static final class Account {
        // 已有库存与已确认交货共用这条边界。-1 表示换仓/旧档首次清点，只建立起点。
        int reserved = -1;
        final Map<String, Integer> paid = new LinkedHashMap<>();
    }
    private final Map<String, Account> accounts = new HashMap<>();

    int paid(String id, String name) {
        var account = accounts.get(id);
        return account == null ? 0 : account.paid.getOrDefault(name, 0);
    }

    int paidTotal(String id) {
        var account = accounts.get(id);
        if (account == null) return 0;
        return account.paid.values().stream().mapToInt(Integer::intValue).sum();
    }

    void start(String id, int initial) {
        accounts.computeIfAbsent(id, k -> {
            var a = new Account();
            a.reserved = initial;
            return a;
        });
    }

    void remove(String id) { accounts.remove(id); }
    void retain(Set<String> ids) { accounts.keySet().retainAll(ids); }
    void rebase() { accounts.values().forEach(a -> a.reserved = -1); }
    void rebase(String id, int initial) {
        var a = accounts.get(id);
        if (a != null) a.reserved = initial;
    }

    boolean observe(String id, int stored) {
        var a = accounts.get(id);
        if (a == null || (a.reserved >= 0 && a.reserved <= stored)) return false;
        a.reserved = stored;
        return true;
    }

    int credit(String id, String name, int assigned, int stored, int limit) {
        var a = accounts.get(id);
        if (a == null || a.reserved < 0 || limit <= 0) return 0;
        int given = a.paid.getOrDefault(name, 0);
        int n = Math.min(limit, Math.min(assigned - given, stored - a.reserved));
        if (n <= 0) return 0;
        a.reserved += n;
        a.paid.put(name, given + n);
        return n;
    }

    JsonObject save() {
        JsonObject root = new JsonObject();
        accounts.forEach((id, a) -> {
            JsonObject value = new JsonObject(), paid = new JsonObject();
            value.addProperty("used", a.reserved);
            a.paid.forEach(paid::addProperty);
            if (paid.size() != 0) value.add("paid", paid);
            root.add(id, value);
        });
        return root;
    }

    void load(JsonObject root, String key, Map<String, ? extends Map<String,Integer>> claims) {
        JsonObject saved = root.has(key) && root.get(key).isJsonObject() ? root.getAsJsonObject(key) : new JsonObject();
        claims.forEach((id, owners) -> {
            var account = new Account();
            accounts.put(id, account);
            if (!saved.has(id) || !saved.get(id).isJsonObject()) return;
            JsonObject value = saved.getAsJsonObject(id);
            try {
                account.reserved = Math.max(-1, value.get("used").getAsInt());
                if (!value.has("paid")) return;
                JsonObject paid = value.getAsJsonObject("paid");
                owners.forEach((name, max) -> {
                    if (paid.has(name)) {
                        int n = Math.min(max, paid.get(name).getAsInt());
                        if (n > 0) account.paid.put(name, n);
                    }
                });
            } catch (RuntimeException malformed) {
                account.reserved = -1;
            }
        });
    }
}
