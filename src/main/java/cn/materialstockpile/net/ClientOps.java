package cn.materialstockpile.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 客户端上行的请求。都用短字段，减小报文体积；每条都带 {@code id} 指明是哪一份任务。
 */
public final class ClientOps {
    public static final String HELLO = "hello";
    public static final String TASK = "task";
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

    /** 刚进服 / 断线重连后拉一次任务目录和自己选中的那份。 */
    public static String hello() {
        JsonObject root = new JsonObject();
        root.addProperty("op", HELLO);
        return root.toString();
    }

    /**
     * 新建或更新一份任务（id 用投影放置的 hashId，同一份投影永远映射到同一个任务）。
     *
     * <p>按需求量从大到小排序，并在报文接近上限时截断——宁可少传几个零碎材料，
     * 也不能让整条任务因为超长而发不出去。
     *
     * @param fileName 来源投影文件名（可以空，界面上会隐藏）
     */
    public static String task(String id, String name, String fileName, Map<String, Integer> needs) {
        return task(id, name, fileName, needs, Payloads.MAX_JSON - 512);
    }

    /**
     * 同上，但可以指定报文预算。
     *
     * <p>本地模式不经过网络，可以直接把整张材料表塞进去，不用担心报文长度。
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
        JsonObject root = new JsonObject();
        root.addProperty("op", TASK);
        root.addProperty("id", id == null ? "" : id);
        root.addProperty("name", name == null ? "" : name);
        root.addProperty("file", fileName == null ? "" : fileName);

        List<Map.Entry<String, Integer>> sorted = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : needs.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0) {
                sorted.add(entry);
            }
        }
        sorted.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));

        JsonArray items = new JsonArray();
        int used = 120 + (id == null ? 0 : id.length()) + (name == null ? 0 : name.length());
        for (Map.Entry<String, Integer> entry : sorted) {
            int cost = entry.getKey().length() + 12;
            if (used + cost > budget) {
                break;
            }
            used += cost;
            JsonArray item = new JsonArray();
            item.add(entry.getKey());
            item.add(entry.getValue());
            items.add(item);
        }
        root.add("items", items);

        JsonArray fillItems = new JsonArray();
        if (fillNeeds != null && !fillNeeds.isEmpty()) {
            List<Map.Entry<String, Integer>> fillSorted = new ArrayList<>();
            for (Map.Entry<String, Integer> entry : fillNeeds.entrySet()) {
                if (entry.getValue() != null && entry.getValue() > 0) {
                    fillSorted.add(entry);
                }
            }
            fillSorted.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
            int fillBudget = Math.max(200, budget - used);
            int fillUsed = 0;
            for (Map.Entry<String, Integer> entry : fillSorted) {
                int cost = entry.getKey().length() + 12;
                if (fillUsed + cost > fillBudget) {
                    break;
                }
                fillUsed += cost;
                JsonArray item = new JsonArray();
                item.add(entry.getKey());
                item.add(entry.getValue());
                fillItems.add(item);
            }
        }
        root.add("fill", fillItems);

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
        return root.toString();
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