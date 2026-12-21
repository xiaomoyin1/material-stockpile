package cn.materialstockpile.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Map;

/**
 * 客户端上行的请求。都用短字段，减小报文体积；每条都带 {@code id} 指明是哪一份任务。
 */
public final class ClientOps {
    public static final String HELLO = "hello";
    public static final String TASK = "task";
    public static final String ADD_FILL = "add_fill";
    public static final String MULTIPLIER = "multiplier";
    public static final String REGION = "region";
    public static final String SELECT = "select";
    public static final String DELETE = "delete";
    public static final String CLAIM = "claim";
    public static final String CLAIM_BATCH = "claim_batch";
    public static final String REFRESH = "refresh";
    public static final String IGNORE = "ignore";
    /** 两套收集模式：建筑材料 / 容器填充物。 */
    public static final String LIST_BLOCK = "block";
    public static final String LIST_FILL = "fill";

    private ClientOps() {
    }

    public static int parseMultiplier(String value) {
        if (value == null) return 0;
        String s = value.trim();
        if (s.isEmpty() || s.length() > 9 || !s.chars().allMatch(c -> c >= '0' && c <= '9')) return 0;
        int n = Integer.parseInt(s);
        return n <= cn.materialstockpile.server.TaskData.MAX_NEED ? n : 0;
    }

    public static String multiplier(String id, int factor) {
        JsonObject root = new JsonObject();
        root.addProperty("op", MULTIPLIER);
        root.addProperty("id", id);
        root.addProperty("multiplier", factor);
        return root.toString();
    }

    /** 刚进服 / 断线重连后拉一次任务目录和自己选中的那份。 */
    public static String hello() {
        JsonObject root = new JsonObject();
        root.addProperty("op", HELLO);
        return root.toString();
    }

    /**
     * 新建或更新一份任务（id 用投影放置的 hashId，同一份投影永远映射到同一个任务）。
     *
     * <p>完整保留两张需求表。报文空间不足时先省略图标样本，仍不足就提示用户。
     *
     * @param fileName 来源投影文件名（可以空，界面上会隐藏）
     */
    public static String task(String id, String name, String fileName, Map<String, Integer> needs) {
        return task(id, name, fileName, needs, Payloads.MAX_JSON - 512);
    }

    /**
     * 同上，但可以指定报文预算。
     *
     * <p>上行长度以 UTF-8 字节数计算。
     */
    public static String task(String id, String name, String fileName, Map<String, Integer> needs, int budget) {
        return task(id, name, fileName, needs, null, budget);
    }

    /** 同上，另带一份容器填充物需求（两套列表分开认领）。 */
    public static String task(String id, String name, String fileName, Map<String, Integer> needs,
                              Map<String, Integer> fillNeeds, int budget) {
        return task(id, name, fileName, needs, fillNeeds, null, budget);
    }

    /** 同上，另带填充物样本 NBT（抽出来画带内容物的图标）。 */
    public static String task(String id, String name, String fileName, Map<String, Integer> needs,
                              Map<String, Integer> fillNeeds,
                              Map<String, net.minecraft.nbt.CompoundTag> fillSamples,
                              int budget) {
        return task(id, name, fileName, needs, fillNeeds, fillSamples, budget, 1);
    }

    public static String task(String id, String name, String fileName, Map<String, Integer> needs,
                              Map<String, Integer> fillNeeds,
                              Map<String, net.minecraft.nbt.CompoundTag> fillSamples,
                              int budget, int multiplier) {
        JsonObject root = new JsonObject();
        root.addProperty("multiplier", multiplier);
        root.addProperty("op", TASK);
        root.addProperty("id", id == null ? "" : id);
        root.addProperty("name", name == null ? "" : name);
        root.addProperty("file", fileName == null ? "" : fileName);

        root.add("items", packNeeds(needs));
        root.add("fill", packNeeds(fillNeeds));

        // 装了东西的潜影盒这类填充物：带上样本 NBT，界面才画得出带内容物的图标
        JsonObject sampleJson = new JsonObject();
        if (fillSamples != null && !fillSamples.isEmpty()) {
            int sampleBudget = 12000;
            int sampleUsed = 0;
            for (Map.Entry<String, net.minecraft.nbt.CompoundTag> entry : fillSamples.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    continue;
                }
                if (fillNeeds == null || !fillNeeds.containsKey(entry.getKey())) {
                    continue;
                }
                String snbt = entry.getValue().toString();
                if (sampleUsed + snbt.length() > sampleBudget) {
                    break;
                }
                sampleUsed += snbt.length();
                sampleJson.addProperty(entry.getKey(), snbt);
            }
        }
        root.add("fillSamples", sampleJson);
        String json = root.toString();
        if (Payloads.fitsRequest(json, budget)) return json;
        root.remove("fillSamples");
        json = root.toString();
        if (Payloads.fitsRequest(json, budget)) return json;
        throw new IllegalArgumentException("投影材料清单过大，请分成几个投影建任务。");
    }

    private static JsonArray packNeeds(Map<String, Integer> input) {
        JsonArray rows = new JsonArray();
        if (input == null) return rows;
        for (var entry : input.entrySet()) {
            if (entry.getValue() == null || entry.getValue() <= 0) continue;
            if (rows.size() == cn.materialstockpile.server.TaskData.MAX_ITEMS) {
                throw new IllegalArgumentException("单张材料表超过 512 种，请分开建任务。");
            }
            JsonArray pair = new JsonArray();
            pair.add(entry.getKey());
            pair.add(entry.getValue());
            rows.add(pair);
        }
        return rows;
    }

    /** 用 Litematica 的选区框定这份任务的仓库区域。 */
    public static String region(String id, String dim, int[] box) {
        JsonObject root = new JsonObject();
        root.addProperty("op", REGION);
        root.addProperty("id", id == null ? "" : id);
        root.addProperty("dim", dim);
        JsonArray boxArray = new JsonArray();
        for (int value : box) {
            boxArray.add(value);
        }
        root.add("box", boxArray);
        return root.toString();
    }

    /** 选中某份任务（只影响自己：HUD 和详情都跟着切）。 */
    public static String select(String id) {
        JsonObject root = new JsonObject();
        root.addProperty("op", SELECT);
        root.addProperty("id", id == null ? "" : id);
        return root.toString();
    }

    public static String delete(String id) {
        JsonObject root = new JsonObject();
        root.addProperty("op", DELETE);
        root.addProperty("id", id == null ? "" : id);
        return root.toString();
    }

    /** 认领某种材料的数量（绝对值，0 = 撤销自己的认领）。 */
    public static String claim(String id, String itemId, int amount) {
        JsonObject root = new JsonObject();
        root.addProperty("op", CLAIM);
        root.addProperty("id", id == null ? "" : id);
        root.addProperty("item", itemId == null ? "" : itemId);
        root.addProperty("amount", amount);
        return root.toString();
    }

    /**
     * 一次认领多种材料（绝对值，0 = 撤销）。
     *
     * <p>合成一个报文发出去，服务端只落盘一次、广播一次——不做的话选十项就是十次存档。
     */
    public static String claimBatch(String id, Map<String, Integer> claims) {
        return claimBatch(id, LIST_BLOCK, claims);
    }

    /** 同上，但指定哪一套列表（block / fill），两套认领互不影响。 */
    public static String claimBatch(String id, String list, Map<String, Integer> claims) {
        JsonObject root = new JsonObject();
        root.addProperty("op", CLAIM_BATCH);
        root.addProperty("id", id == null ? "" : id);
        root.addProperty("list", list == null ? LIST_BLOCK : list);
        JsonArray items = new JsonArray();
        if (claims != null) {
            for (Map.Entry<String, Integer> entry : claims.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    continue;
                }
                JsonArray pair = new JsonArray();
                pair.add(entry.getKey());
                pair.add(entry.getValue());
                items.add(pair);
            }
        }
        root.add("items", items);
        return root.toString();
    }


    /** 忽略 / 取消忽略若干材料（一次提交多项，服务端只保存、广播一次）。 */
    public static String ignore(String id, List<String> itemIds, boolean on) {
        return ignore(id, LIST_BLOCK, itemIds, on);
    }

    /** 同上，但指定哪一套列表（block / fill）。 */
    public static String ignore(String id, String list, List<String> itemIds, boolean on) {
        JsonObject root = new JsonObject();
        root.addProperty("op", IGNORE);
        root.addProperty("id", id == null ? "" : id);
        root.addProperty("list", list == null ? LIST_BLOCK : list);
        root.addProperty("on", on);
        JsonArray items = new JsonArray();
        if (itemIds != null) {
            for (String itemId : itemIds) {
                if (itemId != null && !itemId.isBlank()) {
                    items.add(itemId);
                }
            }
        }
        root.add("items", items);
        return root.toString();
    }
    /** 让服务端重新清点这份任务的仓库。 */
    public static String refresh(String id) {
        JsonObject root = new JsonObject();
        root.addProperty("op", REFRESH);
        root.addProperty("id", id == null ? "" : id);
        return root.toString();
    }
}
