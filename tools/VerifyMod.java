package cn.materialstockpile;

import cn.materialstockpile.client.HudAnchor;
import cn.materialstockpile.client.HudOrder;
import cn.materialstockpile.client.LitematicaBridge;
import cn.materialstockpile.client.MenuLayout;
import cn.materialstockpile.client.MenuLayout.Slot;
import cn.materialstockpile.net.Board;
import cn.materialstockpile.net.ListBatches;
import cn.materialstockpile.client.WarehouseHighlight;
import cn.materialstockpile.server.StockpileServer;
import cn.materialstockpile.net.ClientOps;
import cn.materialstockpile.net.Payloads;
import cn.materialstockpile.net.MessageParts;
import cn.materialstockpile.server.WarehouseIndex;
import net.minecraft.core.BlockPos;
import cn.materialstockpile.net.TaskList;
import cn.materialstockpile.server.ContainerCounter;
import cn.materialstockpile.server.StockpileScanner;
import cn.materialstockpile.server.StockpileState;
import cn.materialstockpile.server.TaskData;
import cn.materialstockpile.util.WorldKey;
import cn.materialstockpile.util.BoxMath;
import cn.materialstockpile.util.MaterialAmounts;
import cn.materialstockpile.util.ClaimPlanner;
import cn.materialstockpile.util.ContainerNeeds;
import cn.materialstockpile.util.ItemIds;
import cn.materialstockpile.util.ItemSignature;
import cn.materialstockpile.util.CollectDemand;
import cn.materialstockpile.util.RowBand;
import cn.materialstockpile.util.ScrollBar;
import cn.materialstockpile.util.ClaimText;
import cn.materialstockpile.util.FileName;
import cn.materialstockpile.util.FileTaskId;
import fi.dy.masa.litematica.materials.MaterialListEntry;
import io.netty.buffer.Unpooled;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;

/**
 * 离线校验：不启动游戏，直接加载 Minecraft / Litematica / 本模组的类跑检查。
 *
 * <p>覆盖这些面：
 * <ol>
 *   <li>fabric.mod.json 元数据、双端入口类能否加载、mixin 配置是否登记；</li>
 *   <li>板子 / 任务 / 存档的 JSON 往返，多任务目录与玩家选择，老单任务存档迁移；</li>
 *   <li>认领规则（不能超额、可撤销、别人认领过还能继续认）；</li>
 *   <li>容器清点（潜影盒、收纳袋、嵌套深度、过滤）；</li>
 *   <li>扫描状态机（多任务共享预算、冷却重启、变更才发布、超大区域拒绝）；</li>
 *   <li>HUD 四角坐标；</li>
 *   <li>Mixin 注入点（读字节码核对 @Mixin 目标 / @Inject 方法 / 注入点）。</li>
 * </ol>
 *
 * <p>注意：Minecraft 的 Bootstrap 会重定向 System.out，所以先把原始控制台流抓住。
 */
public final class VerifyMod {
    private static final PrintStream OUT = System.out;

    private static int passed;
    private static int failed;
    private static boolean bootstrapped;

    public static void main(String[] args) {
        checkMetadata();

        try {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            bootstrapped = true;
            check("Minecraft 注册表 bootstrap", true);
        } catch (Throwable t) {
            check("Minecraft 注册表 bootstrap", false);
            print("        " + t);
        }

        if (bootstrapped) {
            bindMinimalComponents();
            run("板子 JSON", VerifyMod::checkBoard);
            run("任务与存档（多任务）", VerifyMod::checkTasks);
            run("认领规则", VerifyMod::checkClaims);
            run("备货倍数与混合仓库", VerifyMod::checkMultiplier);
            run("容器清点", VerifyMod::checkCounter);
            run("材料条目 -> 需求表", VerifyMod::checkMaterialEntries);
            run("扫描状态机", VerifyMod::checkScanner);
            run("建筑和容器分别绑定仓库", VerifyMod::checkRegions);
            run("仓库绑定保护", VerifyMod::checkLocks);
            run("交付账本与仓库复核", VerifyMod::checkDeliveries);
            run("HUD 锚点", VerifyMod::checkHudAnchor);
            run("主菜单列位置", VerifyMod::checkMenuLayout);
            run("文件名处理", VerifyMod::checkFileName);
            run("文件任务 id", VerifyMod::checkFileTaskId);
            run("认领文字（玩家名）", VerifyMod::checkClaimText);
            run("HUD 排序（认领优先）", VerifyMod::checkHudOrder);
            run("潜影盒换算", VerifyMod::checkBoxMath);
            run("批量认领计算", VerifyMod::checkClaimPlanner);
            run("框选行区间", VerifyMod::checkRowBand);
            run("材料总品种及去重", VerifyMod::checkKindCounts);
            run("独立进度和容器入库", VerifyMod::checkFillProgress);
        run("仅本人认领的行计背包", VerifyMod::checkClaimedInventory);
            run("滚动条拖动", VerifyMod::checkScrollBar);
            run("忽略材料", VerifyMod::checkIgnore);
            run("容器填充物", VerifyMod::checkContainerNeeds);
            run("两套收集模式", VerifyMod::checkTwoLists);
            run("品种键", VerifyMod::checkItemSignature);
            run("区块未加载时保留统计", VerifyMod::checkScanPause);
            run("双箱子只算一次", VerifyMod::checkChestHalves);
            run("配置面板", VerifyMod::checkConfigPanel);
            run("本地模式文件名", VerifyMod::checkWorldKey);
            run("客户端配置默认值", VerifyMod::checkClientDefaults);
            run("QuickCraft 自动收集联动", VerifyMod::checkQuickCraft);
            run("Mixin 注入点", VerifyMod::checkMixinWiring);
            run("报文编解码", VerifyMod::checkCodec);
        } else {
            print("[SKIP] 依赖注册表的检查（bootstrap 不可用）");
        }

        print("");
        print("RESULT: " + passed + " passed, " + failed + " failed");
        OUT.flush();
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void run(String title, Runnable body) {
        print("");
        print("-- " + title + " --");
        try {
            body.run();
        } catch (Throwable t) {
            check(title + " 执行未抛异常", false);
            t.printStackTrace(OUT);
        }
    }

    // ------------------------------------------------------------------
    // 元数据
    // ------------------------------------------------------------------

    private static void checkMetadata() {
        try (InputStream in = VerifyMod.class.getClassLoader().getResourceAsStream("fabric.mod.json")) {
            check("fabric.mod.json 已打进包里", in != null);
            if (in == null) {
                return;
            }
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            com.google.gson.JsonObject meta = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            check("mod id == material_stockpile",
                    "material_stockpile".equals(meta.get("id").getAsString()));
            check("environment == *", "*".equals(meta.get("environment").getAsString()));
            check("version == 2.45.1", "2.45.1".equals(meta.get("version").getAsString()));

            String mainEntry = meta.getAsJsonObject("entrypoints").getAsJsonArray("main").get(0).getAsString();
            String clientEntry = meta.getAsJsonObject("entrypoints").getAsJsonArray("client").get(0).getAsString();
            check("主入口可加载: " + mainEntry, loads(mainEntry));
            check("客户端入口可加载: " + clientEntry, loads(clientEntry));

            com.google.gson.JsonObject depends = meta.getAsJsonObject("depends");
            SharedConstants.tryDetectVersion();
            String mc = SharedConstants.getCurrentVersion().id();
            check("依赖与当前 Minecraft " + mc + " 匹配",
                    ("~" + mc + "-").equals(depends.get("minecraft").getAsString()));
            check("依赖 fabric-networking-api-v1", depends.has("fabric-networking-api-v1"));
            check("依赖 fabric-lifecycle-events-v1", depends.has("fabric-lifecycle-events-v1"));
            check("不强行依赖 litematica（服务端也要能跑）", !depends.has("litematica"));

            com.google.gson.JsonObject suggests = meta.getAsJsonObject("suggests");
            check("建议 litematica", suggests.has("litematica"));
            check("建议 malilib", suggests.has("malilib"));
            check("建议 fabric-rendering-v1", suggests.has("fabric-rendering-v1"));

            check("登记了 mixin 配置", meta.has("mixins")
                    && meta.getAsJsonArray("mixins").get(0).getAsJsonObject()
                    .get("config").getAsString().equals("material_stockpile.litematica.mixins.json"));
            check("mixin 只在客户端加载", meta.has("mixins")
                    && "client".equals(meta.getAsJsonArray("mixins").get(0).getAsJsonObject()
                    .get("environment").getAsString()));
        } catch (Throwable t) {
            check("元数据检查未抛异常", false);
            print("        " + t);
        }
    }

    private static boolean loads(String className) {
        try {
            Class.forName(className, false, VerifyMod.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            print("        " + t);
            return false;
        }
    }

    /**
     * 离线环境下 Bootstrap 只注册物品、不绑定物品组件，ItemStack 会抛
     * 「Components not bound yet」。这里给测试用到的物品绑一张最小组件表：
     * 只影响这个校验进程，和游戏里的真实行为无关。
     */
    private static void bindMinimalComponents() {
        List<Item> items = List.of(Items.STONE, Items.DIRT, Items.GLASS, Items.STICK, Items.APPLE,
                Items.SHULKER_BOX, Items.BUNDLE, Items.DIAMOND, Items.OAK_LOG);
        int bound = 0;
        for (Item item : items) {
            try {
                Holder.Reference<Item> holder = item.builtInRegistryHolder();
                if (!holder.areComponentsBound()) {
                    holder.bindComponents(DataComponentMap.builder()
                            .set(DataComponents.MAX_STACK_SIZE, 64)
                            .build());
                }
                bound++;
            } catch (Throwable t) {
                print("        bind " + item + " failed: " + t);
            }
        }
        check("测试用物品组件已手动绑定", bound == items.size());
    }

    // ------------------------------------------------------------------
    // 板子
    // ------------------------------------------------------------------

    private static void checkBoard() {
        Board board = new Board();
        board.id = "task-1";
        board.name = "验证塔";
        board.fileName = "验证塔.litematic";
        board.hasBox = true;
        board.dim = "minecraft:overworld";
        board.box = new int[]{1, 2, 3, 4, 5, 6};
        board.editor = "Steve";
        board.scanPercent = 88;
        board.rows.add(new Board.Row("minecraft:stone", 100, 40,
                List.of(new Board.Claim("Steve", 30), new Board.Claim("Alex", 20))));
        board.rows.add(new Board.Row("minecraft:glass", 10, 10, List.of()));

        Board back = Board.fromJson(board.toJson());
        check("往返: 任务 id", "task-1".equals(back.id));
        check("往返: 任务名", "验证塔".equals(back.name));
        check("往返: 文件名", "验证塔.litematic".equals(back.fileName));
        check("往返: 仓库坐标", java.util.Arrays.equals(back.box, new int[]{1, 2, 3, 4, 5, 6}));
        check("往返: 扫描进度", back.scanPercent == 88);
        check("往返: 条目数", back.rows.size() == 2);

        Board.Row stone = back.rows.get(0);
        check("往返: 认领明细", stone.claims().size() == 2
                && stone.claimBy("Steve") == 30 && stone.claimBy("Alex") == 20);
        check("认领合计 = 50", stone.claimTotal() == 50);
        check("无人认领的缺口 = 10", stone.unclaimedMissing() == 10);
        check("缺口 = 60", back.totalMissing() == 60L);
        check("需求总数 = 110", back.totalNeed() == 110L);
        check("进度 = 50/110", Math.abs(back.progress() - 50.0 / 110.0) < 1.0E-9);
        check("只列缺口时只剩 1 项", back.sortedRows(true).size() == 1);
        check("按缺口排序，石头在前", "minecraft:stone".equals(back.sortedRows(false).get(0).id()));

        // HUD 用稳定顺序：按需求从大到小，收集过程中不跳
        Board stable = new Board();
        stable.id = "stable";
        stable.rows.add(new Board.Row("minecraft:stone", 1000, 900, List.of()));
        stable.rows.add(new Board.Row("minecraft:glass", 500, 0, List.of()));
        stable.rows.add(new Board.Row("minecraft:dirt", 300, 300, List.of()));
        check("稳定排序按需求从大到小（缺口小的石头仍在前）",
                "minecraft:stone".equals(stable.sortedByNeed(false).get(0).id()));
        check("缺口排序会先列缺口大的玻璃", "minecraft:glass".equals(stable.sortedRows(true).get(0).id()));
        check("只列缺口时收齐的行消失", stable.sortedByNeed(true).size() == 2);

        // 收集过程中顺序完全不变：需求相同按 id，跟缺口无关
        Board tieA = new Board();
        tieA.id = "tie";
        tieA.rows.add(new Board.Row("minecraft:stone", 500, 0, List.of()));
        tieA.rows.add(new Board.Row("minecraft:glass", 500, 0, List.of()));
        List<String> before = tieA.sortedByNeed(true).stream().map(Board.Row::id).toList();
        Board tieB = new Board();
        tieB.id = "tie";
        tieB.rows.add(new Board.Row("minecraft:stone", 500, 480, List.of()));
        tieB.rows.add(new Board.Row("minecraft:glass", 500, 0, List.of()));
        List<String> after = tieB.sortedByNeed(true).stream().map(Board.Row::id).toList();
        check("收集推进时行顺序不变（需求相同按 id）", before.equals(after));

        // 界面列表：收齐的排到最后
        Board display = new Board();
        display.id = "display";
        display.rows.add(new Board.Row("minecraft:stone", 100, 0, List.of()));
        display.rows.add(new Board.Row("minecraft:glass", 900, 900, List.of()));
        display.rows.add(new Board.Row("minecraft:dirt", 300, 0, List.of()));
        List<String> order = display.sortedForDisplay().stream().map(Board.Row::id).toList();
        check("收齐的材料排到最后", "minecraft:glass".equals(order.get(order.size() - 1)));
        check("未收齐的按需求从大到小", order.get(0).equals("minecraft:dirt")
                && order.get(1).equals("minecraft:stone"));
        check("坏 JSON 退化成空板而不是崩溃", Board.fromJson("{不是 json").isEmpty());
        check("空字符串退化成空板", Board.fromJson("").isEmpty());
    }

    // ------------------------------------------------------------------
    // 多任务 + 存档
    // ------------------------------------------------------------------

    private static void checkTasks() {
        StockpileState state = new StockpileState();
        TaskData tower = state.ensureTask("task-tower");
        tower.name = "塔";
        tower.fileName = "塔.litematic";
        tower.required.put("minecraft:stone", 1000);

        TaskData farm = state.ensureTask("task-farm");
        farm.name = "农场";
        farm.required.put("minecraft:glass", 64);

        check("两份任务并存", state.tasks.size() == 2);
        check("ensureTask 幂等（同一 id 拿到同一份）", state.ensureTask("task-tower") == tower);
        // 空 id 会自动生成一个，单独用一份 state 验证，别污染上面的两份
        StockpileState idState = new StockpileState();
        check("空 id 会自动生成", !idState.ensureTask("").id.isBlank());

        state.select("Steve", "task-farm");
        check("玩家选择生效", "task-farm".equals(state.selectedTask("Steve").id));
        check("没选过的人默认第一份", "task-tower".equals(state.selectedTask("Alex").id));

        TaskList catalogue = state.catalogue();
        check("目录里有两条", catalogue.tasks.size() == 2);
        TaskList.Summary summary = catalogue.find("task-farm");
        check("目录概要带上需求总量", summary != null && summary.need() == 64L);
        check("目录概要进度为 0（还没清点）", summary != null && Math.abs(summary.progress()) < 1.0E-9);
        TaskList.Summary towerSummary = catalogue.find("task-tower");
        check("目录概要带文件名", towerSummary != null && "塔.litematic".equals(towerSummary.fileName()));

        // 目录 JSON 往返（客户端靠它显示文件名）
        TaskList parsedCatalogue = TaskList.fromJson(catalogue.toJson());
        check("目录 JSON 往返保留文件名",
                parsedCatalogue.find("task-tower") != null
                        && "塔.litematic".equals(parsedCatalogue.find("task-tower").fileName()));

        String json = state.toJson();
        StockpileState reloaded = new StockpileState();
        reloaded.fromJson(json);
        check("存档往返: 任务数", reloaded.tasks.size() == 2);
        check("存档往返: 材料需求", reloaded.task("task-tower").required.getOrDefault("minecraft:stone", 0) == 1000);
        check("存档往返: 任务名", "农场".equals(reloaded.task("task-farm").name));
        check("存档往返: 文件名", "塔.litematic".equals(reloaded.task("task-tower").fileName));
        check("存档往返: 玩家选择", "task-farm".equals(reloaded.selectedTask("Steve").id));

        check("删除任务", reloaded.removeTask("task-farm"));
        check("删掉后选择回落到剩下的任务", "task-tower".equals(reloaded.selectedTask("Steve").id));

        // 老版本（1.x）单任务存档迁移
        StockpileState migrated = new StockpileState();
        migrated.fromJson("{\"name\":\"老塔\",\"required\":{\"minecraft:stone\":12},"
                + "\"hasBox\":true,\"dim\":\"minecraft:overworld\",\"box\":[0,0,0,1,1,1],\"editor\":\"Steve\"}");
        check("老单任务存档迁移成一份任务", migrated.tasks.size() == 1);
        check("迁移保留任务名", "老塔".equals(migrated.firstTask().name));
        check("迁移补上了 id", !migrated.firstTask().id.isBlank());
        check("迁移保留需求", migrated.firstTask().required.getOrDefault("minecraft:stone", 0) == 12);

        Map<String, Integer> many = new LinkedHashMap<>();
        for (int i = 0; i < 4096; i++) {
            many.put("minecraft:test_" + i, 1);
        }
        TaskData big = new TaskData();
        big.required.putAll(many);
        big.fillRequired.putAll(many);
        TaskData bigBack = TaskData.fromJson(big.toJson());
        check("4096 种建筑材料与 4096 种填充物存档往返无裁剪",
                bigBack.required.equals(many) && bigBack.fillRequired.equals(many));

        TaskData clamped = TaskData.fromJson(
                "{\"required\":{\"minecraft:stone\":999999999},\"hasBox\":false}");
        check("单项需求被夹到上限", clamped.required.getOrDefault("minecraft:stone", 0) == TaskData.MAX_NEED);

        // 仓库区域：服务端和本地模式共用一份校验
        TaskData regionTask = new TaskData();
        regionTask.required.put("minecraft:stone", 10);
        regionTask.stored.put("minecraft:stone", 3);
        long beforeVersion = regionTask.version;
        check("设仓库区域成功", regionTask.applyRegion("minecraft:overworld",
                new int[]{10, 64, 10, 20, 70, 20}, StockpileScanner.MAX_VOLUME));
        check("设完 hasBox 为真", regionTask.hasBox);
        check("设完记下维度", "minecraft:overworld".equals(regionTask.dim));
        check("设完坐标归一化", regionTask.box[0] == 10 && regionTask.box[3] == 20);
        check("设完清空旧清点结果", regionTask.stored.isEmpty());
        check("设完抬版本号", regionTask.version > beforeVersion);

        TaskData tooBig = new TaskData();
        check("超过上限的框选被拒绝", !tooBig.applyRegion("minecraft:overworld",
                new int[]{0, 0, 0, 4000, 4000, 4000}, StockpileScanner.MAX_VOLUME));
        check("被拒绝时不置 hasBox", !tooBig.hasBox);
        check("坐标不完整被拒绝", !tooBig.applyRegion("minecraft:overworld",
                new int[]{0, 0, 0}, StockpileScanner.MAX_VOLUME));
        check("null 坐标被拒绝", !tooBig.applyRegion("minecraft:overworld", null, StockpileScanner.MAX_VOLUME));

        TaskData repaired = TaskData.fromJson(
                "{\"hasBox\":false,\"dim\":\"minecraft:overworld\",\"box\":[1,2,3,4,5,6]}");
        check("老存档 hasBox=false 但有坐标时会修复", repaired.hasBox);

        StockpileState snapshotSource = new StockpileState();
        TaskData snapshotTask = snapshotSource.ensureTask("snap");
        snapshotTask.required.put("minecraft:stone", 10);
        snapshotTask.stored.put("minecraft:stone", 4);
        snapshotTask.stored.put("minecraft:glass", 999);
        Board snapshot = snapshotTask.snapshot();
        check("快照带上扫描进度", snapshot.scanPercent == 100);
        check("快照只包含任务里的材料", snapshot.rows.size() == 1);
        check("快照里已存数量正确", snapshot.rows.get(0).got() == 4);

        snapshotTask.replaceStored(Map.of("minecraft:stone", 6));
        check("清点结果变化会抬版本号", snapshotTask.version == 1 && snapshotTask.dirty);
        snapshotTask.dirty = false;
        snapshotTask.replaceStored(Map.of("minecraft:stone", 6));
        check("清点结果没变不抬版本号", snapshotTask.version == 1 && !snapshotTask.dirty);
    }

    // ------------------------------------------------------------------
    // 认领
    // ------------------------------------------------------------------

    private static void checkClaims() {
        TaskData task = new TaskData();
        task.id = "claim";
        task.required.put("minecraft:stone", 100);
        task.required.put("minecraft:glass", 10);

        check("首次认领成功", task.setClaim("minecraft:stone", "Steve", 30) == null);
        check("认领数字正确", task.claimedBy("minecraft:stone", "Steve") == 30);
        TaskData race = new TaskData();
        race.required.put("minecraft:stone", 100);
        race.stored.put("minecraft:stone", 60);
        check("同时认领时服务端按库存拒绝超额", race.setClaim("minecraft:stone", "A", 30) == null
                && race.setClaim("minecraft:stone", "B", 30) != null
                && race.setClaim("minecraft:stone", "B", 10) == null);
        race.stored.put("minecraft:stone", 100);
        check("仓库收齐后仍可撤销原认领", race.setClaim("minecraft:stone", "A", 0) == null);
        check("别人可以继续认领", task.setClaim("minecraft:stone", "Alex", 50) == null);
        check("合计 80", task.claimedTotal("minecraft:stone") == 80);
        check("超额被拒绝", task.setClaim("minecraft:stone", "Alex", 71) != null);
        check("刚好填满可以", task.setClaim("minecraft:stone", "Alex", 70) == null);
        check("合计正好等于需求", task.claimedTotal("minecraft:stone") == 100);
        check("已满时别人再加一个被拒绝", task.setClaim("minecraft:stone", "Bob", 1) != null);

        check("调低自己的认领（不占别人额度）", task.setClaim("minecraft:stone", "Alex", 10) == null);
        check("调低后合计 40", task.claimedTotal("minecraft:stone") == 40);
        check("撤销认领", task.setClaim("minecraft:stone", "Alex", 0) == null);
        check("撤销后只剩 Steve", task.claimedTotal("minecraft:stone") == 30
                && task.claimedBy("minecraft:stone", "Alex") == 0);

        check("任务里没有的物品不能认领", task.setClaim("minecraft:dirt", "Steve", 1) != null);
        check("空玩家名被拒绝", task.setClaim("minecraft:stone", "", 1) != null);

        task.setClaim("minecraft:glass", "Steve", 4);
        StockpileState state = new StockpileState();
        state.tasks.put(task.id, task);
        StockpileState reloaded = new StockpileState();
        reloaded.fromJson(state.toJson());
        TaskData loaded = reloaded.task("claim");
        check("认领会跟着存档保存", loaded != null
                && loaded.claimedBy("minecraft:stone", "Steve") == 30
                && loaded.claimedBy("minecraft:glass", "Steve") == 4);

        // 任务里已经没有的材料，认领要顺手清掉
        TaskData pruned = new TaskData();
        pruned.id = "prune";
        pruned.required.put("minecraft:stone", 10);
        pruned.setClaim("minecraft:stone", "Steve", 5);
        check("认领一个已删除的物品会失败而不是留下脏数据", pruned.setClaim("minecraft:glass", "Steve", 5) != null);
    }

    // ------------------------------------------------------------------
    // 容器清点
    // ------------------------------------------------------------------

    private static void checkCounter() {
        Set<String> filter = new HashSet<>(List.of(
                "minecraft:stone", "minecraft:shulker_box", "minecraft:stick"));

        Container container = new StubContainer(
                new ItemStack(Items.STONE, 10),
                new ItemStack(Items.DIRT, 5),
                shulkerOf(new ItemStack(Items.STONE, 27)),
                bundleOf(new ItemStack(Items.STICK, 3)));

        Map<String, Integer> out = new HashMap<>();
        ContainerCounter.countContainer(container, out, filter);
        check("石头 = 10(散装) + 27(潜影盒里)", out.getOrDefault("minecraft:stone", 0) == 37);
        check("不在任务里的泥土被过滤", !out.containsKey("minecraft:dirt"));
        check("潜影盒本体也计 1 个", out.getOrDefault("minecraft:shulker_box", 0) == 1);
        check("收纳袋内容也计数", out.getOrDefault("minecraft:stick", 0) == 3);

        Map<String, Integer> emptyOut = new HashMap<>();
        ContainerCounter.countContainer(new StubContainer(ItemStack.EMPTY, ItemStack.EMPTY), emptyOut, filter);
        check("空箱子清点结果是空", emptyOut.isEmpty());

        // 4 层潜影盒：前 4 个盒子算数，第 5 层（石头）不再深入
        ItemStack deep = new ItemStack(Items.STONE, 5);
        for (int i = 0; i < 4; i++) {
            deep = shulkerOf(deep);
        }
        Map<String, Integer> deepOut = new HashMap<>();
        ContainerCounter.addStack(deep, deepOut, null, 0);
        check("嵌套盒本体计 4 个", deepOut.getOrDefault("minecraft:shulker_box", 0) == 4);
        check("超过深度上限的内容不再计数", !deepOut.containsKey("minecraft:stone"));
    }

    // ------------------------------------------------------------------
    // 材料条目 -> 需求表
    // ------------------------------------------------------------------

    private static void checkMaterialEntries() {
        List<MaterialListEntry> entries = new ArrayList<>();
        entries.add(new MaterialListEntry(new ItemStack(Items.STONE, 1), 12000, 9000, 0, 3000));
        entries.add(new MaterialListEntry(new ItemStack(Items.GLASS, 1), 640, 0, 0, 640));
        entries.add(new MaterialListEntry(new ItemStack(Items.STICK, 1), 64, 64, 0, 0));
        entries.add(new MaterialListEntry(new ItemStack(Items.STONE, 1), 12, 12, 0, 0));
        entries.add(new MaterialListEntry(ItemStack.EMPTY, 999, 999, 0, 0));

        Map<String, Integer> needs = LitematicaBridge.needsFromEntries(entries, 1);
        check("石头两条合并成 12012", needs.getOrDefault("minecraft:stone", 0) == 12012);
        check("玻璃 640", needs.getOrDefault("minecraft:glass", 0) == 640);
        check("空条目被忽略（只有 3 种）", needs.size() == 3);

        Map<String, Integer> doubled = LitematicaBridge.needsFromEntries(entries, 2);
        check("倍数 2 生效", doubled.getOrDefault("minecraft:glass", 0) == 1280);
        check("倍数下限 1（传 0 不放大）",
                LitematicaBridge.needsFromEntries(entries, 0).getOrDefault("minecraft:glass", 0) == 640);

        String taskJson = ClientOps.task("task-abc", "验证塔", "verify.litematic", needs);
        check("任务报文带 op=task", taskJson.contains("\"op\":\"task\""));
        check("任务报文带任务 id", taskJson.contains("task-abc"));
        check("任务报文带文件名", taskJson.contains("\"file\":\"verify.litematic\""));
        check("任务报文含三种材料", taskJson.contains("minecraft:stone")
                && taskJson.contains("minecraft:glass") && taskJson.contains("minecraft:stick"));
    }

    // ------------------------------------------------------------------
    // 扫描状态机（多任务）
    // ------------------------------------------------------------------

    private static void checkMultiplier() {
        String stone = "minecraft:stone", apple = "minecraft:apple";
        check("倍数解析仅接受有效整数", ClientOps.parseMultiplier(" 3 ") == 3
                && ClientOps.parseMultiplier("1.5") == 0 && ClientOps.parseMultiplier("-1") == 0
                && ClientOps.parseMultiplier("100000001") == 0 && ClientOps.parseMultiplier("0") == 0
                && ClientOps.parseMultiplier("99999999999999999999") == 0 && ClientOps.parseMultiplier("") == 0);
        var command = com.google.gson.JsonParser.parseString(ClientOps.multiplier("test", 5)).getAsJsonObject();
        check("修改报文是指定任务的绝对倍数", "test".equals(command.get("id").getAsString())
                && "multiplier".equals(command.get("op").getAsString()) && command.get("multiplier").getAsInt() == 5);
        var single = LitematicaBridge.needsFromEntries(
                List.of(new MaterialListEntry(new ItemStack(Items.STONE, 1), 64, 24, 0, 40)), 1);
        var fill = Map.of(apple, 6);
        var create = com.google.gson.JsonParser.parseString(ClientOps.task("test", "备料", "塔.litematic",
                single, fill, null, 30000, 2)).getAsJsonObject();
        check("投影发送单份材料和初始倍数", create.get("multiplier").getAsInt() == 2
                && create.getAsJsonArray("items").get(0).getAsJsonArray().get(1).getAsInt() == 64
                && create.getAsJsonArray("fill").get(0).getAsJsonArray().get(1).getAsInt() == 6);
        StockpileState state = new StockpileState();
        TaskData t = state.ensureTask("test");
        check("新任务应用投影的两倍，含填充物", t.importNeeds(single, fill, 2) == null
                && t.required.get(stone) == 128 && t.fillRequired.get(apple) == 12);
        TaskData file = state.ensureTask("file:塔.litematic");
        check("文件任务从单份调整到五份", file.importNeeds(single, fill, 1) == null
                && file.setMultiplier(5) == null && file.requiredTotal() == 320 && file.fillRequired.get(apple) == 30);
        check("不同任务互不影响", t.multiplier() == 2 && t.requiredTotal() == 128);
        t.applyRegion("minecraft:overworld", new int[]{1, 1, 1, 2, 1, 1}, StockpileScanner.MAX_VOLUME);
        Container box = new StubContainer(new ItemStack(Items.STONE, 40),
                shulkerOf(new ItemStack(Items.APPLE, 8)), new ItemStack(Items.DIRT, 20));
        FakeWarehouse probe = new FakeWarehouse();
        probe.boxes.put(new BlockPos(1, 1, 1), box);
        probe.boxes.put(new BlockPos(2, 1, 1), new StubContainer());
        t.scan.tick(probe, t, 1, 4);
        check("扫描一半时修改倍数不重置扫描", t.setMultiplier(3) == null && t.stored.isEmpty());
        t.scan.tick(probe, t, 1, 4);
        check("扫描包含只存在于填充物表的嵌套物品", t.stored.getOrDefault(apple, 0) == 8
                && t.stored.size() == 2 && !t.stored.containsKey("minecraft:dirt"));
        check("2 倍改 3 倍不会叠乘，库存保持原数", t.requiredTotal() == 192 && t.missingTotal() == 152
                && t.requiredTotal("fill") == 18 && t.missingTotal("fill") == 10);
        check("重复设置三倍不放大", t.setMultiplier(3) == null && t.requiredTotal() == 192
                && t.stored.get(stone) == 40 && t.hasBox);
        Board board = Board.fromJson(t.snapshot().toJson());
        check("客户端详情同步倍数和两种目标量", board.multiplier == 3 && board.totalNeed() == 192
                && board.fillTotalNeed() == 18 && board.fillTotalMissing() == 10);
        check("QuickCraft 收集请求只取换算后的缺口", CollectDemand.missingByItem(board.visibleRows()).get(stone) == 152);
        check("按选中项认领不会超过实际缺口", ClaimPlanner.planFill(board.rows, "Steve").get(stone) == 152
                && ClaimPlanner.planAdd(board.rows, "Steve", 1000).get(stone) == 152);
        t.setClaim(stone,"Bag",152);
        t.setClaim("fill",apple,"Bag",10);
        board = Board.fromJson(t.snapshot().toJson());
        t.setClaim(stone,"Bag",0);
        t.setClaim("fill",apple,"Bag",0);
        Board bagA = board.displayWithCarried("Bag", Map.of(stone, 20));
        Board bagB = board.displayWithCarried("Bag", Map.of(stone, 10));
        check("背包刷新基于原库存，不累加上一轮背包", bagA.totalMissing() == 132 && bagB.totalMissing() == 142
                && board.totalMissing() == 152 && bagB.multiplier == 3 && bagB.box[3] == 2);
        check("背包清空回到仓库库存", board.displayWithCarried("Bag", Map.of()).totalMissing() == 152);
        board = board.displayWithCarried("Bag", Map.of(stone, 152, apple, 4));
        check("背包抵扣两页缺口，不提前显示已齐", board.totalMissing() == 0 && board.fillTotalMissing() == 6
                && !board.allComplete() && board.combinedProgress() < 1 && t.missingTotal() == 152);
        board = board.displayWithCarried("Bag", Map.of(stone, 152, apple, 10));
        check("两页都齐后整体进度才到 100%", board.allComplete() && board.combinedProgress() == 1.0);
        t.setClaim(stone, "Alex", 90);
        t.setClaim("fill", apple, "Steve", 9);
        check("只认领填充物也能显示 HUD", t.snapshot().hasVisibleClaim("Steve"));
        t.setIgnored("fill", apple, true);
        check("忽略的填充物不触发认领 HUD", !t.snapshot().hasVisibleClaim("Steve"));
        check("忽略填充物后面板仍能选中以取消忽略", t.snapshot().sortedFillDisplay().size() == 1
                && t.snapshot().fillVisibleRows().isEmpty());
        t.setIgnored("fill", apple, false);
        String previous = t.toJson().toString();
        check("拒绝冲掉认领的降倍，所有数据不变", t.setMultiplier(1) != null && t.toJson().toString().equals(previous));
        check("无效倍率和超限倍率拒绝且原子回退", t.setMultiplier(0) != null && t.setMultiplier(-1) != null
                && t.setMultiplier(Integer.MAX_VALUE) != null && t.setMultiplier(2000000) != null
                && previous.equals(t.toJson().toString()));
        check("降低倍数保留所有有效分工和仓库", t.setMultiplier(2) == null && t.claimedTotal(stone) == 90
                && t.claimedTotal("fill", apple) == 9 && t.stored.get(stone) == 40 && t.box[3] == 2);
        check("重新导入同一任务保留手动倍数", t.importNeeds(single, fill, 9) == null
                && t.multiplier() == 2 && t.required.get(stone) == 128 && t.fillRequired.get(apple) == 12);
        t.fillSamples.put(apple, "{}");
        state.select("Alex", t.id);
        StockpileState back = new StockpileState();
        back.fromJson(state.toJson());
        TaskData loaded = back.selectedTask("Alex");
        check("存档恢复两个任务独立倍数", loaded.multiplier() == 2 && back.task(file.id).multiplier() == 5
                && loaded.importMultiplier(8) == 2 && loaded.requiredTotal() == 128);
        TaskList.Summary summary = TaskList.fromJson(back.catalogue().toJson()).find(t.id);
        check("目录同步倍率与总需求", summary.multiplier() == 2 && summary.need() == 140 && summary.players() == 2);
        check("重新载入后降到一倍精确还原", loaded.setClaim(stone, "Alex", 0) == null
                && loaded.setClaim("fill", apple, "Steve", 0) == null && loaded.setMultiplier(1) == null
                && loaded.required.equals(single) && loaded.fillRequired.equals(fill));
        check("填充物样本不依赖认领持久化", TaskData.fromJson(loaded.toJson()).fillSamples.containsKey(apple));
        TaskData legacy = TaskData.fromJson("{\"required\":{\"minecraft:stone\":64},\"hasBox\":false}");
        check("旧存档原量视为一份，未绑定仓库不变", legacy.multiplier() == 1 && !legacy.hasBox
                && legacy.setMultiplier(4) == null && legacy.required.get(stone) == 256);
        check("旧快照默认一倍", Board.fromJson("{}").multiplier == 1);
        check("拒绝无效选区后原坐标不变", !t.applyRegion("other", new int[]{0,0,0,300,300,300}, StockpileScanner.MAX_VOLUME)
                && t.box[0] == 1 && t.box[3] == 2 && "minecraft:overworld".equals(t.dim));
        TaskData overlap = new TaskData();
        overlap.importNeeds(Map.of(stone, 5), Map.of(stone, 4), 2);
        overlap.replaceStored(Map.of(stone, 12));
        Board shared = overlap.snapshot();
        check("同一种库存只分配一次", shared.totalStored() == 10 && shared.fillTotalMissing() == 6
                && overlap.missingTotal("fill") == 6);
        overlap.setClaim("fill", stone, "Bag", 3);
        shared = overlap.snapshot().displayWithCarried("Bag", Map.of(stone, 3));
        check("同物品两页共享一个仓库缺口", CollectDemand.warehouseTargets(overlap.snapshot()).get(stone) == 6);
        check("背包同种物品只分配一次", shared.totalStored() == 10 && shared.fillTotalMissing() == 3);
        overlap.setIgnored(stone, true);
        check("忽略建筑行后库存可供填充物使用", overlap.snapshot().fillTotalMissing() == 0);
        TaskData boundary = new TaskData();
        check("单项上限可以精确达到", boundary.importNeeds(Map.of(stone, 1), Map.of(apple, 50000000), 2) == null
                && boundary.fillRequired.get(apple) == TaskData.MAX_NEED);
        check("仅填充物超限同样整体拒绝", boundary.setMultiplier(3) != null && boundary.required.get(stone) == 2);
        boolean reversible = true;
        for (int n : new int[]{1, 2, 7, 999, 81, 3, 1, 10000, 1}) {
            reversible &= legacy.setMultiplier(n) == null && legacy.required.get(stone) == 64 * n;
        }
        check("多轮改倍不积累误差", reversible);
    }

    private static final class FakeWarehouse implements WarehouseIndex.Probe {
        final Map<BlockPos, Container> boxes = new LinkedHashMap<>();
        int chunks, reads;
        int missingX = Integer.MIN_VALUE;
        @Override public boolean loaded(int cx, int cz) { return cx != missingX; }
        @Override public Iterable<BlockPos> positions(int cx, int cz) {
            chunks++;
            if (!loaded(cx, cz)) return null;
            return boxes.keySet().stream().filter(p -> (p.getX() >> 4) == cx && (p.getZ() >> 4) == cz).toList();
        }
        @Override public Container at(BlockPos pos) {
            reads++;
            if (!loaded(pos.getX() >> 4, pos.getZ() >> 4)) throw new AssertionError("未加载区块被访问");
            return boxes.get(pos);
        }
        void stone(BlockPos pos, int n) {
            boxes.put(pos, new StubContainer(new ItemStack(Items.STONE, n)));
        }
    }

    private static TaskData warehouse(int... bounds) {
        TaskData task = new TaskData();
        task.required.put("minecraft:stone", 500);
        task.hasBox = true;
        task.setBox(bounds);
        return task;
    }

    private static void checkDeliveries() {
        String dim = "minecraft:overworld", stone = "minecraft:stone";
        TaskData t = new TaskData();
        t.id = "contributions";
        t.importNeeds(Map.of(stone,4),Map.of(stone,8),1);
        int[] a = {0,64,0,2,64,0}, b = {16,64,0,18,64,0};
        t.bindRegion("block", dim, a);
        t.bindRegion("fill", dim, b);
        var world = new FakeWarehouse();
        var p = new BlockPos(0,64,0);
        var q = new BlockPos(16,64,0);
        var r = new BlockPos(17,64,0);
        world.stone(p, 0); world.stone(q, 0); world.stone(r, 0);
        t.scan.tick(world,t,256,64);
        t.fillScan.tick(world,t,256,64);
        check("同种分领，甲负责建筑4和容器2，乙负责容器6", t.setClaim("block",stone,"Alex",4)==null
                && t.setClaim("fill",stone,"Alex",2)==null && t.setClaim("fill",stone,"Steve",6)==null);
        world.stone(q,2);
        t.fillScan.markChanged(q);
        t.fillScan.recordClick("Alex", Map.of(), Map.of(stone,2));
        check("未核对的点击不提前结算", t.confirmDelivery("fill",stone,"Alex")==0 && t.deliveredBy("fill",stone,"Alex")==0);
        t.fillScan.tick(world,t,256,64);
        Board snap = Board.fromJson(t.snapshot().toJson());
        var row = snap.fillRows.getFirst();
        check("甲交2后个人缺0乙仍缺6团队缺6", snap.supportsTracking && row.deliveredBy("Alex")==2
                && row.outstandingBy("Steve")==6 && row.warehouseMissing()==6 && row.unclaimedMissing()==0
                && row.carriedLimit("Alex")==0 && HudOrder.myShare(snap,"Alex").fillTotalMissing()==0
                && HudOrder.myShare(snap,"Steve").fillTotalMissing()==6);
        check("容器交付不会补建筑，同一背包不抵两次", snap.rows.getFirst().outstandingBy("Alex")==4
                && snap.displayWithCarried("Alex",Map.of(stone,20)).fillTotalMissing()==6);
        check("自动交付后一笔不能再手动确认",t.confirmDelivery("fill",stone,"Steve")==0);
        check("按物品定位仅匹配有货的箱子", t.fillScan.matching(java.util.Set.of(stone)).equals(List.of(q))
                && t.fillScan.matching(java.util.Set.of("minecraft:apple")).isEmpty() && t.scan.matching(java.util.Set.of(stone)).isEmpty());
        t.dirty=false;
        long v=t.version;
        check("同区反向重绑不清库存、不丢索引、不推送",t.bindRegion("fill",dim,new int[]{18,64,0,16,64,0})==null
                && t.version==v && !t.dirty && t.fillStored.get(stone)==2 && t.fillScan.settled() && t.fillScan.containerCount()==2);
        world.stone(r,3);
        t.fillScan.markChanged(r);
        t.fillScan.tick(world,t,256,64);
        check("漏斗入库不猜交货人，非认领人不能确认",t.deliveredBy("fill",stone,"Steve")==0
                && t.confirmDelivery("fill",stone,"Pat")==0 && t.confirmDelivery("fill",stone,"Alex")==0);
        check("清点后只能确认实际新增的3个", t.confirmDelivery("fill",stone,"Steve")==3
                && t.confirmDelivery("fill",stone,"Steve")==0 && t.deliveredBy("fill",stone,"Steve")==3);
        var restored = TaskData.fromJson(t.toJson().toString());
        check("断线与重启后保留个人交付，首次清点前不能确认", restored.deliveredBy("fill",stone,"Alex")==2
                && restored.deliveredBy("fill",stone,"Steve")==3 && restored.confirmDelivery("fill",stone,"Steve")==0);
        restored.fillScan.tick(world,restored,256,64);
        check("重启后不重复确认",restored.confirmDelivery("fill",stone,"Steve")==0);
        world.stone(q,0);
        restored.fillScan.markChanged(q);
        restored.fillScan.tick(world,restored,256,64);
        var loss=restored.snapshot().fillRows.getFirst();
        check("取出后新增2个团队缺口，已交者不返工",loss.unclaimedMissing()==2 && loss.outstandingBy("Alex")==0
                && loss.outstandingBy("Steve")==3 && ClaimPlanner.allowedFor(loss,"Pat")==2
                && restored.setClaim("fill",stone,"Pat",3)!=null && restored.setClaim("fill",stone,"Pat",2)==null);
        check("撤销只释放待交数量，已交保留",restored.setClaim("fill",stone,"Steve",0)==null
                && restored.claimedBy("fill",stone,"Steve")==3 && restored.deliveredBy("fill",stone,"Steve")==3);
        restored.fillScan.unload(1,0);
        check("卸载后不能确认或定位，保留上次库存",restored.confirmDelivery("fill",stone,"Pat")==0
                && restored.fillScan.matching(java.util.Set.of(stone)).isEmpty() && restored.fillStored.get(stone)==3);
        TaskData shared=new TaskData();
        shared.importNeeds(Map.of(stone,4),Map.of(stone,8),1);
        shared.applyRegion(dim,a,4000000);
        world.stone(p,1);
        shared.scan.tick(world,shared,256,64);
        shared.setClaim("block",stone,"Alex",3);
        shared.setClaim("fill",stone,"Alex",8);
        check("认领前已有库存不能确认",shared.confirmDelivery("block",stone,"Alex")==0);
        world.stone(p,6);
        shared.scan.markChanged(p);
        shared.scan.recordClick("Alex", Map.of(stone,1), Map.of(stone,6));
        shared.scan.tick(world,shared,256,64);
        check("共享仓同笔交货先建筑3再容器2",shared.deliveredBy("block",stone,"Alex")==3
                && shared.deliveredBy("fill",stone,"Alex")==2 && shared.confirmDelivery("fill",stone,"Alex")==0);
        long before=shared.version;
        shared.bindRegion("fill",dim,a);
        shared.applyRegion(dim,a,4000000);
        check("共享和旧版重复绑定不清仓",shared.version==before && shared.scan.settled() && shared.stored.get(stone)==6);
        shared.scan.recordClick("Alex", Map.of(stone,6), Map.of(stone,10));
        shared.scan.markChanged(p);
        shared.scan.tick(world,shared,256,64);
        world.stone(p,9);
        shared.scan.markChanged(p);
        shared.scan.tick(world,shared,256,64);
        check("净增为零的点击不会抵扣下一批漏斗入库",shared.deliveredBy("fill",stone,"Alex")==2
                && shared.confirmDelivery("fill",stone,"Alex")==3);
        TaskData clicks=warehouse(0,64,0,2,64,0);
        world.stone(p,0);
        clicks.scan.tick(world,clicks,256,64);
        clicks.setClaim(stone,"Alex",2);
        clicks.setClaim(stone,"Steve",6);
        clicks.scan.recordClick("Alex",Map.of(),Map.of(stone,2));
        clicks.scan.recordClick("Alex",Map.of(stone,2),Map.of());
        clicks.scan.recordClick("Steve",Map.of(),Map.of(stone,2));
        world.stone(p,2);
        clicks.scan.markChanged(p);
        clicks.scan.tick(world,clicks,256,64);
        check("同刻甲放回再取走后乙入库，交付只算乙", clicks.deliveredBy("block",stone,"Alex")==0
                && clicks.deliveredBy("block",stone,"Steve")==2);
        clicks.setIgnored(stone,true);
        clicks.setIgnored(stone,false);
        clicks.scan.recordClick("Alex",Map.of(stone,2),Map.of(stone,4));
        world.stone(p,4);
        clicks.scan.markChanged(p);
        clicks.scan.tick(world,clicks,256,64);
        check("取消忽略后的首笔入库立即生效",clicks.deliveredBy("block",stone,"Alex")==2);
        clicks.setClaim(stone,"Pat",4);
        clicks.scan.recordClick("Steve",Map.of(stone,4),Map.of(stone,6));
        clicks.scan.recordClick("Pat",Map.of(stone,6),Map.of(stone,8));
        world.stone(p,6);
        clicks.scan.markChanged(p);
        clicks.scan.tick(world,clicks,256,64);
        check("多人同时交货净增不足时不猜归属，实际增量只能确认一次",
                clicks.deliveredBy("block",stone,"Steve")==2 && clicks.deliveredBy("block",stone,"Pat")==0
                && clicks.confirmDelivery("block",stone,"Pat")==2 && clicks.confirmDelivery("block",stone,"Steve")==0);
        var idle=warehouse(0,0,0,47,0,0);
        for (int i=0;i<3;i++) idle.scan.tick(world,idle,2,1);
        idle.dirty=false;
        for(int i=0;i<408;i++) idle.scan.tick(world,idle,2,1);
        check("空仓跨刻复核两次不重复推送",!idle.dirty && idle.scan.percent()==100);
        idle.scan.refresh();
        for(int i=0;i<3;i++)idle.scan.tick(world,idle,2,1);
        check("显式重扫必须推送结束状态",idle.dirty && idle.scan.percent()==100);
    }

    private static com.google.gson.JsonObject lockRequest(TaskData task, boolean fill, boolean lock) {
        String json = ClientOps.lockRegion(task.snapshot(), fill, lock);
        return com.google.gson.JsonParser.parseString(json).getAsJsonObject();
    }

    private static void checkLocks() {
        String dim = "minecraft:overworld", stone = "minecraft:stone";
        int[] a = {0,64,0,2,64,0}, b = {16,64,0,18,64,0}, c={33,64,0,34,64,0};
        var alex=java.util.UUID.randomUUID();
        var steve=java.util.UUID.randomUUID();
        var state = new StockpileState();
        TaskData task=state.ensureTask("locked");
        task.importNeeds(Map.of(stone,4),Map.of(stone,8),1);
        state.select("Alex",task.id);
        check("未绑定仓不能上锁",task.changeLock(lockRequest(task,false,true),alex,"Alex",false)!=null
                && !task.hasLockedRegion());
        check("新版分仓请求开启自动锁定，旧版指令保持原格式",ClientOps.region(task.id,"fill",dim,b).contains("lockAfterBind")
                && !ClientOps.region(task.id,dim,b).contains("lockAfterBind") && !Board.fromJson("{}").supportsLocks);
        check("容器先绑定自动锁定，未绑定建筑仓不受影响",task.bindAndLock("fill",dim,b,alex,"Alex")==null
                && task.lockOwner(true).equals("Alex") && task.lockOwner(false).isEmpty());
        check("锁定容器仓后仍可独立绑定建筑仓",task.bindAndLock("block",dim,a,steve,"Steve")==null
                && task.lockOwner(false).equals("Steve") && task.lockOwner(true).equals("Alex"));
        var world=new FakeWarehouse();
        var pa=new BlockPos(1,64,0);
        var pb=new BlockPos(16,64,0);
        world.stone(pa,1); world.stone(pb,3);
        task.scan.tick(world,task,256,64);
        task.fillScan.tick(world,task,256,64);
        check("上锁后正常清点与认领",task.fillStored.get(stone)==3 && task.stored.get(stone)==1
                && task.setClaim("fill",stone,"Alex",5)==null);
        var personal=task.snapshot().displayWithCarried("Alex",Map.of(stone,5));
        var roundTrip=Board.fromJson(personal.toJson());
        check("个人快照和网络往返保留两把锁且不发送玩家UUID",personal.locked(true) && roundTrip.supportsLocks
                && roundTrip.lockOwner(true).equals("Alex") && roundTrip.lockOwner(false).equals("Steve")
                && !personal.toJson().contains(alex.toString()) && !personal.toJson().contains(steve.toString()));
        long version=task.version;
        check("锁定后拒绝改绑解绑及旧版覆盖",task.clearRegion("fill")!=null && task.bindRegion("fill",dim,c)!=null
                && task.bindAndLock("block",dim,c,alex,"Alex")!=null && !task.applyRegion(dim,c,4000000)
                && task.version==version && task.fillStored.get(stone)==3 && task.stored.get(stone)==1);
        check("同位置重复绑定不抢锁不重扫",task.bindAndLock("fill",dim,b,steve,"Steve")==null
                && task.version==version && task.lockOwner(true).equals("Alex") && task.fillScan.settled());
        check("锁定任务不能直接删除，玩家选择保留",!state.removeTask(task.id) && state.selectedTask("Alex")==task);
        var unlock=lockRequest(task,true,false);
        check("重名不同UUID不能解锁",task.changeLock(unlock,steve,"Alex",false)!=null && task.version==version);
        var wrong=unlock.deepCopy();
        wrong.getAsJsonObject("area").addProperty("dim","minecraft:the_nether");
        check("拒绝过期坐标和不完整请求", task.changeLock(wrong,alex,"Alex",false)!=null
                && task.changeLock(new com.google.gson.JsonObject(),alex,"Alex",false)!=null && task.version==version);
        world.stone(pb,5);
        task.fillScan.markChanged(pb);
        task.fillScan.recordClick("Alex",Map.of(stone,3),Map.of(stone,5));
        task.fillScan.tick(world,task,256,64);
        check("锁定不影响自动交货和高亮", task.deliveredBy("fill",stone,"Alex")==2
                && task.fillScan.matching(java.util.Set.of(stone)).equals(List.of(pb)));
        check("库存变化后锁定者可解锁，仅释放容器仓锁",task.changeLock(unlock,alex,"Renamed",false)==null
                && task.lockOwner(true).isEmpty() && task.lockOwner(false).equals("Steve")
                && task.fillStored.get(stone)==5 && task.fillScan.settled() && task.deliveredBy("fill",stone,"Alex")==2);
        check("未锁定页不能合并进另一页已锁定的仓库", task.bindRegion("fill",dim,a)!=null && task.separateRegions());
        check("手动重新上锁后旧解锁操作失效",task.changeLock(lockRequest(task,true,true),alex,"Alex",false)==null
                && task.changeLock(unlock,alex,"Alex",false)!=null && task.snapshot().locked(true));
        var restored=TaskData.fromJson(task.toJson().toString());
        check("重启保留两仓锁与锁定者身份",restored.snapshot().lockRevision==task.snapshot().lockRevision
                && restored.lockOwner(false).equals("Steve") && restored.lockOwner(true).equals("Alex")
                && restored.changeLock(lockRequest(restored,true,false),steve,"Steve",false)!=null);
        check("管理员可代为解锁且不会自动解绑",restored.changeLock(lockRequest(restored,true,false),steve,"Steve",true)==null
                && restored.hasRegion(true) && restored.lockOwner(true).isEmpty() && !restored.lockOwner(false).isEmpty());
        check("解绑无锁页保留另一页的锁",restored.clearRegion("fill")==null && restored.hasLockedRegion()
                && restored.clearRegion("block")!=null && restored.lockOwner(false).equals("Steve"));
        task.importNeeds(Map.of(stone,5),Map.of(stone,9),1);
        task.setMultiplier(2); task.refreshRegion(true);
        check("重新导入、调倍数和重新清点保留锁",task.snapshot().locked(true) && task.snapshot().locked(false));
        check("两页分别解锁后可删除",task.changeLock(lockRequest(task,true,false),alex,"Alex",false)==null
                && task.changeLock(lockRequest(task,false,false),steve,"Steve",false)==null && state.removeTask(task.id));
        TaskData legacy = new TaskData();
        legacy.id="old";
        legacy.required.put(stone,4);
        legacy.applyRegion(dim,a,4000000);
        var old=legacy.toJson();
        old.remove("lockRevision");
        legacy=TaskData.fromJson(old);
        check("旧档默认不锁，手动锁定共享仓两页生效", !legacy.hasLockedRegion()
                && legacy.changeLock(lockRequest(legacy,true,true),alex,"Alex",false)==null
                && legacy.snapshot().locked(false) && legacy.snapshot().locked(true));
        check("共享锁禁止旧版覆盖和从任一页拆仓", !legacy.applyRegion(dim,c,4000000)
                && legacy.clearRegion("block")!=null && legacy.bindRegion("fill",dim,b)!=null);
        check("共享仓解锁后允许拆分和重新合并",legacy.changeLock(lockRequest(legacy,false,false),alex,"Alex",false)==null
                && legacy.bindRegion("fill",dim,b)==null && legacy.bindAndLock("fill",dim,a,steve,"Steve")==null
                && !legacy.separateRegions() && legacy.lockOwner(true).equals("Steve") && legacy.lockOwner(false).equals("Steve"));
    }

    private static void checkRegions() {
        String dim = "minecraft:overworld", nether = "minecraft:the_nether";
        String stone = "minecraft:stone", apple = "minecraft:apple";
        int[] a = {3,64,3,1,64,1}, b = {18,64,2,16,64,1};
        var state = new StockpileState();
        TaskData task = state.ensureTask("dual");
        state.select("Steve",task.id);
        task.importNeeds(Map.of(stone,4),Map.of(stone,8,apple,5),1);
        check("新建任务先绑容器仓", task.bindRegion("fill",dim,b)==null && task.hasRegion(true)
                && !task.hasBox && task.separateRegions() && state.catalogue().find(task.id).hasBox());
        var pending=task.snapshot();
        check("未绑定的建筑仓不会借用容器仓", !pending.region(false).hasBox() && pending.region(true).hasBox()
                && pending.region(true).box()[0]==16 && pending.region(true).scanPercent()==0);
        check("旧客户端不能覆盖分仓", !task.applyRegion(dim,a,StockpileScanner.MAX_VOLUME));
        FakeWarehouse world = new FakeWarehouse();
        var pa = new BlockPos(2,64,2);
        var pb = new BlockPos(17,64,1);
        world.boxes.put(pa,new StubContainer(new ItemStack(Items.STONE,10), new ItemStack(Items.APPLE,63)));
        world.boxes.put(pb,new StubContainer(new ItemStack(Items.STONE,3), new ItemStack(Items.APPLE,1)));
        world.stone(new BlockPos(7,64,1),64);
        task.scan.tick(world,task,4,4);
        task.fillScan.tick(world,task,4,4);
        check("只扫容器仓且排除两仓之间的箱子", world.reads==1 && task.missingTotal()==4
                && task.missingTotal("fill")==9 && task.fillStored.get(stone)==3);
        check("分仓分别认领同物品", task.setClaim("block",stone,"Steve",4)==null
                && task.setClaim("fill",stone,"Alex",5)==null && task.setClaim("fill",stone,"Steve",1)!=null);
        check("后绑建筑仓保留原容器库存", task.bindRegion("block",dim,a)==null && task.fillStored.get(stone)==3
                && task.fillScan.containerCount()==1 && task.regionBox(false)[0]==1);
        task.scan.tick(world,task,4,4);
        task.fillScan.tick(world,task,4,4);
        Board both = Board.fromJson(task.snapshot().toJson());
        check("建筑仓超额不会补容器仓同一材料", both.totalMissing()==0 && both.fillTotalMissing()==9
                && both.rows.getFirst().stored()==10 && task.fillStored.get(stone)==3 && !task.stored.containsKey(apple));
        check("分仓目录的两种进度独立", state.catalogue().find(task.id).buildProgress()==1.0
                && state.catalogue().find(task.id).fillProgress()==4.0/13);
        check("两套坐标随快照同步", both.supportsRegions && both.separateRegions()
                && both.region(true).box()[0]==16 && both.region(false).box()[0]==1
                && both.region(true).scanPercent()==100 && both.region(false).scanPercent()==100);
        var personal = both.displayWithCarried("Alex",Map.of(stone,5,apple,5));
        check("分仓个人视图保留区域且只抵扣本人认领", personal.fillTotalMissing()==4
                && personal.region(true).box()[0]==16 && personal.supportsRegions
                && Board.fromJson(personal.toJson()).fillTotalMissing()==9);
        check("忽略建筑不会把建筑仓库存挪给容器", task.setIgnored("block",stone,true)
                && task.missingTotal("fill")==9 && task.setIgnored("block",stone,false));
        var highlight = new WarehouseHighlight.Region(personal,true);
        check("独立高亮只覆盖所选仓库，切页停止", highlight.contains(17,64,1) && !highlight.contains(2,64,2)
                && highlight.matches(both,dim,true) && !highlight.matches(both,dim,false));
        task.refreshRegion(true);
        check("重新清点只重启当前仓库", task.snapshot().region(true).scanPercent()==0 && task.scan.percent()==100
                && task.scan.containerCount()==1 && task.fillStored.get(stone)==3);
        task.fillScan.tick(world,task,4,4);
        check("卸载一侧不干扰另一仓", task.fillScan.unload(1,0) && !task.scan.unload(1,0)
                && !task.snapshot().region(true).loaded() && task.snapshot().region(false).loaded());
        world.stone(pa,1);
        task.scan.markChanged(pa);
        task.scan.tick(world,task,4,4);
        check("一仓未加载时另一仓可继续更新", task.stored.get(stone)==1 && task.fillStored.get(stone)==3);
        var restored = new StockpileState();
        restored.fromJson(state.toJson());
        TaskData copy = restored.selectedTask("Steve");
        check("存档重载保留两套区域与认领，库存重新清点", copy.separateRegions() && copy.hasRegion(true)
                && copy.regionBox(true)[0]==16 && copy.regionBox(false)[0]==1 && copy.stored.isEmpty()
                && copy.fillStored.isEmpty() && copy.claimedBy("fill",stone,"Alex")==5 && copy.claimedBy("block",stone,"Steve")==4);
        copy.scan.tick(world,copy,32,16);
        copy.fillScan.tick(world,copy,32,16);
        check("重载后分仓实扫", copy.stored.get(stone)==1 && copy.fillStored.get(stone)==3);
        String before = copy.toJson().toString();
        check("部分重叠、超大、缺坐标和无效页均拒绝且不改原值",
                copy.bindRegion("fill",dim,new int[]{3,64,3,10,65,4})!=null
                && copy.bindRegion("fill",dim,new int[]{0,0,0,400,400,400})!=null
                && copy.bindRegion("fill",dim,new int[3])!=null && copy.bindRegion("other",dim,b)!=null
                && before.equals(copy.toJson().toString()) && copy.fillStored.get(stone)==3);
        check("不同维度允许相同坐标", copy.bindRegion("fill",nether,a)==null && copy.separateRegions()
                && copy.regionDim(true).equals(nether) && copy.regionDim(false).equals(dim) && copy.stored.get(stone)==1);
        check("清除建筑仓保留容器仓与双方认领", copy.clearRegion("block")==null && !copy.hasBox
                && copy.hasRegion(true) && copy.claimedBy("fill",stone,"Alex")==5 && copy.claimedBy("block",stone,"Steve")==4);
        check("解除最后一页后回到未绑定", copy.clearRegion("fill")==null && !copy.hasBox
                && !copy.separateRegions() && !copy.snapshot().region(true).hasBox());
        copy.bindRegion("block",dim,a);
        check("先绑建筑仓，容器未绑定状态也能存档", !TaskData.fromJson(copy.toJson()).snapshot().region(true).hasBox()
                && TaskData.fromJson(copy.toJson()).separateRegions());
        check("完全相同的选区合为共享仓", copy.bindRegion("fill",dim,new int[]{1,64,1,3,64,3})==null && !copy.separateRegions());
        world.stone(pa,6);
        copy.scan.tick(world,copy,10,4);
        copy.fillScan.tick(world,copy,10,4);
        check("共享仓仅清点一次并按建筑优先分配", copy.storedTotal()==4 && copy.storedTotal("fill")==2
                && copy.fillScan.containerCount()==0 && !copy.toJson().has("fillRegion"));
        TaskData legacy = TaskData.fromJson(copy.toJson());
        legacy.scan.tick(world,legacy,10,4);
        check("旧档默认共享，改容器仓保留建筑仓", !legacy.separateRegions() && legacy.bindRegion("fill",dim,b)==null
                && legacy.storedTotal()==6 && legacy.storedTotal("fill")==0 && legacy.box[0]==1);
        TaskData reverse = TaskData.fromJson(copy.toJson());
        reverse.scan.tick(world,reverse,10,4);
        check("旧档改建筑仓时原区域留给填充", reverse.bindRegion("block",dim,b)==null
                && reverse.regionBox(true)[0]==1 && reverse.storedTotal("fill")==6 && reverse.storedTotal()==0);
        check("调整倍数不改变两仓", reverse.setMultiplier(2)==null && reverse.regionBox(true)[0]==1
                && reverse.regionBox(false)[0]==16 && reverse.storedTotal("fill")==6);
        var msg = com.google.gson.JsonParser.parseString(ClientOps.region("dual","fill",dim,b)).getAsJsonObject();
        check("分仓报文独立于旧仓库指令", msg.get("op").getAsString().equals(ClientOps.PAGE_REGION)
                && msg.get("list").getAsString().equals("fill") && msg.getAsJsonArray("box").get(0).getAsInt()==18
                && !ClientOps.PAGE_REGION.equals(ClientOps.REGION) && ClientOps.clearRegion("dual","block").contains("clear_region")
                && ClientOps.refresh("dual","fill").contains("fill"));
    }

    private static void checkScanner() {
        FakeWarehouse probe = new FakeWarehouse();
        TaskData task = warehouse(0, 0, 0, 99, 99, 99);
        String stone = "minecraft:stone";
        check("有仓库时首次扫描前进度为零，未框选时不显示清点", task.snapshot().scanPercent == 0
                && new TaskData().snapshot().scanPercent == 100);
        BlockPos first = new BlockPos(0, 0, 0);
        for (int i = 0; i < 100; ++i) probe.stone(new BlockPos(i, 0, i), 1);
        probe.stone(new BlockPos(1, 100, 1), 10);
        probe.stone(new BlockPos(100, 0, 1), 20);
        task.scan.tick(probe, task, 256, 64);
        check("100 万格稀疏选区只枚举 49 个区块、读取 100 个容器", probe.chunks == 49 && probe.reads == 100);
        check("只缓存选区内的位置，不统计上下层与边界外物品", task.scan.containerCount() == 100
                && task.stored.get(stone) == 100 && task.version == 1);
        task.dirty = false;
        task.scan.tick(probe, task, 256, 64);
        check("静止时不重新读容器", probe.reads == 100 && probe.chunks == 49 && !task.dirty);
        probe.stone(first, 11);
        for (int i = 0; i < 30; ++i) task.scan.markChanged(first);
        task.scan.markChanged(new BlockPos(-1, 0, 0));
        task.scan.tick(probe, task, 256, 64);
        check("同一容器 30 次标脏合并成一次，更新库存差额", probe.reads == 101 && probe.chunks == 49
                && task.stored.get(stone) == 110 && task.dirty && task.version == 2);
        task.dirty = false;
        task.scan.markChanged(first);
        task.scan.tick(probe, task, 256, 64);
        check("物品数量没变不重推", !task.dirty && task.version == 2);
        BlockPos added = new BlockPos(5, 6, 7);
        probe.stone(added, 4);
        task.scan.markChanged(added);
        task.scan.tick(probe, task, 256, 64);
        check("新放容器及时纳入索引", task.scan.containerCount() == 101 && task.stored.get(stone) == 114);
        probe.boxes.remove(added);
        task.scan.markChanged(added);
        task.scan.tick(probe, task, 256, 64);
        check("拆掉容器扣回原库存", task.scan.containerCount() == 100 && task.stored.get(stone) == 110);
        probe.stone(first, 2);
        probe.boxes.remove(new BlockPos(9,0,9));
        for (int i=0; i<WarehouseIndex.AUDIT_TICKS; ++i) task.scan.tick(probe, task, 256, 64);
        check("漏掉通知时，周期复核能纠正改动和移除", task.stored.get(stone) == 100 && task.scan.containerCount() == 99);

        FakeWarehouse sparse = new FakeWarehouse();
        TaskData sliced = warehouse(-16, 0, -1, 17, 0, 0);
        BlockPos a = new BlockPos(-1, 0, -1), b = new BlockPos(17, 0, 0);
        sparse.stone(a, 5);
        sparse.stone(b, 7);
        sliced.scan.tick(sparse, sliced, 2, 2);
        check("负坐标选区按区块预算分帧，未完成不发布", sliced.stored.isEmpty() && sparse.chunks == 2
                && sliced.scan.percent() > 0 && sliced.scan.percent() < 100);
        sparse.stone(a, 10);
        sliced.scan.markChanged(a);
        sliced.scan.tick(sparse, sliced, 2, 8);
        check("复核途中已扫位置被修改时优先重读", sliced.stored.get(stone) == 17 && sliced.scan.percent() == 100);
        sliced.scan.markChanged(b);
        sparse.boxes.put(b, new StubContainer(new ItemStack(Items.DIRT, 7)));
        sliced.scan.tick(sparse, sliced, 4, 4);
        check("容器仍在但只剩无关材料，旧数清除", sliced.stored.get(stone) == 10 && sliced.scan.containerCount() == 2);
        TaskData other = warehouse(16, 0, 0, 17, 0, 0);
        other.scan.tick(sparse, other, 4, 4);
        check("不同任务的索引互不影响", other.stored.isEmpty() && sliced.stored.get(stone) == 10);
        sliced.applyRegion("minecraft:overworld", new int[]{16,0,0,17,0,0}, StockpileScanner.MAX_VOLUME);
        sliced.scan.tick(sparse, sliced, 4, 4);
        check("改变选区时丢弃旧容器的缓存", sliced.stored.isEmpty() && sliced.scan.containerCount() == 1);
        TaskData huge = warehouse(0,0,0,200,99,200);
        int n = sparse.chunks;
        huge.scan.tick(sparse, huge, 256, 64);
        check("超大选区不触碰任何区块", huge.boxVolume() > StockpileScanner.MAX_VOLUME && n == sparse.chunks);

        TaskData retry = warehouse(0,0,0,1,0,0);
        FakeWarehouse retryWorld = new FakeWarehouse();
        retryWorld.stone(first, 9);
        retry.scan.tick(retryWorld, retry, 4, 4);
        retry.dirty = false;
        retry.scan.refresh();
        check("手动刷新保留库存并标明扫描尚未完成", retry.stored.get(stone) == 9 && retry.snapshot().scanPercent == 0);
        retry.scan.tick(retryWorld, retry, 4, 4);
        check("库存不变也通知首次清点完成", retry.dirty && retry.snapshot().scanPercent == 100);
        check("仓库更新只推送变化任务的详情", StockpileServer.shouldSendDetail(retry, true)
                && !StockpileServer.shouldSendDetail(huge, true) && !StockpileServer.shouldSendDetail(null, true)
                && StockpileServer.shouldSendDetail(huge, false) && StockpileServer.shouldSendDetail(null, false));
        StockpileState state = new StockpileState();
        state.tasks.put("retry", retry);
        retry.dirty = false;
        StockpileScanner.tick(null, state);
        check("维度不可用时保留库存并报告仓库未加载", retry.dirty && !retry.snapshot().boxLoaded
                && retry.stored.get(stone) == 9 && retry.scan.containerCount() == 0);
        retry.dirty = false;
        StockpileScanner.tick(null, state);
        retry.scan.refresh();
        check("缺失维度不重复推送，刷新时也不会误报加载", !retry.dirty && !retry.snapshot().boxLoaded);
        retry.scan.tick(retryWorld, retry, 4, 4);
        check("维度恢复后重建索引并推送同数量库存", retry.dirty && retry.snapshot().boxLoaded
                && retry.stored.get(stone) == 9 && retry.scan.containerCount() == 1);
    }

    private static void checkHudAnchor() {
        int pw = 100;
        int ph = 50;
        int margin = 4;
        int canvasW = 800;
        int canvasH = 400;

        int[] topLeft = HudAnchor.compute(HudAnchor.TOP_LEFT, canvasW, canvasH, pw, ph, margin, margin);
        check("左上角坐标", topLeft[0] == margin && topLeft[1] == margin);

        int[] topRight = HudAnchor.compute(HudAnchor.TOP_RIGHT, canvasW, canvasH, pw, ph, margin, margin);
        check("右上角坐标", topRight[0] == canvasW - pw - margin && topRight[1] == margin);

        int[] bottomLeft = HudAnchor.compute(HudAnchor.BOTTOM_LEFT, canvasW, canvasH, pw, ph, margin, margin);
        check("左下角坐标", bottomLeft[0] == margin && bottomLeft[1] == canvasH - ph - margin);

        int[] bottomRight = HudAnchor.compute(HudAnchor.BOTTOM_RIGHT, canvasW, canvasH, pw, ph, margin, margin);
        check("右下角坐标", bottomRight[0] == canvasW - pw - margin && bottomRight[1] == canvasH - ph - margin);

        check("默认锚点是右下角", HudAnchor.BOTTOM_RIGHT.equals(HudAnchor.DEFAULT));
        check("旧配置里的未知锚点退回默认", HudAnchor.BOTTOM_RIGHT.equals(HudAnchor.normalize("SOMEWHERE")));
        check("空值退回默认", HudAnchor.BOTTOM_RIGHT.equals(HudAnchor.normalize(null)));
        check("大小写不敏感", HudAnchor.TOP_LEFT.equals(HudAnchor.normalize(" Top_Left ")));

        int[] topCenter = HudAnchor.compute(HudAnchor.TOP_CENTER, canvasW, canvasH, pw, ph, margin, margin);
        check("上中坐标水平居中", topCenter[0] == (canvasW - pw) / 2 && topCenter[1] == margin);
        check("上中有中文名", !HudAnchor.displayName(HudAnchor.TOP_CENTER).isBlank());

        int[] bottomCenter = HudAnchor.compute(HudAnchor.BOTTOM_CENTER, canvasW, canvasH, pw, ph, margin, margin);
        check("下中坐标水平居中", bottomCenter[0] == (canvasW - pw) / 2 && bottomCenter[1] == canvasH - ph - margin);
        check("下中有中文名", !HudAnchor.displayName(HudAnchor.BOTTOM_CENTER).isBlank());
        check("面板里的 center 映射到下中", HudAnchor.BOTTOM_CENTER.equals(HudAnchor.normalize("center")));

        String cycled = HudAnchor.BOTTOM_RIGHT;
        for (int i = 0; i < 6; i++) {
            cycled = HudAnchor.next(cycled);
        }
        check("锚点循环六次回到原点", HudAnchor.BOTTOM_RIGHT.equals(cycled));
        check("六种锚点都有中文名", !HudAnchor.displayName(HudAnchor.TOP_LEFT).isBlank()
                && !HudAnchor.displayName(HudAnchor.TOP_RIGHT).isBlank()
                && !HudAnchor.displayName(HudAnchor.BOTTOM_LEFT).isBlank()
                && !HudAnchor.displayName(HudAnchor.BOTTOM_RIGHT).isBlank());

        int[] squeezed = HudAnchor.compute(HudAnchor.BOTTOM_RIGHT, 10, 10, 200, 100, 4, 4);
        check("面板比屏幕大时不出现负坐标", squeezed[0] == 0 && squeezed[1] == 0);
    }

    // ------------------------------------------------------------------
    // 主菜单第三列第三行
    // ------------------------------------------------------------------

    private static void checkMenuLayout() {
        Slot anchor = new Slot(12, 74, 93, 20);
        Slot sync = new Slot(238, 30, 93, 20);
        Slot folder = new Slot(125, 74, 93, 20);
        List<Slot> menu = List.of(anchor, folder, sync, new Slot(238, 52, 93, 20));
        Slot target = new Slot(238, 74, 93, 20);
        check("第三列第三行，紧邻打开原理图文件夹", target.equals(MenuLayout.findSlot(menu, 1280, 685)));
        check("不依赖其他模组提供文件夹按钮", target.equals(MenuLayout.findSlot(List.of(anchor), 1280, 685)));
        check("仅需容纳三列，第一行保留原位", target.equals(MenuLayout.findSlot(menu, 339, 102))
                && sync.equals(menu.get(2)) && folder.equals(menu.get(1)));
        check("沿用当前语言的实际按钮宽度", new Slot(332, 74, 140, 20).equals(
                MenuLayout.findSlot(List.of(new Slot(12, 74, 140, 20)), 640, 320)));
        check("目标被占只下移备货板", new Slot(238, 96, 93, 20).equals(
                MenuLayout.findSlot(List.of(anchor, target), 640, 320)));
        check("避开跨行覆盖的控件", new Slot(238, 118, 93, 20).equals(
                MenuLayout.findSlot(List.of(anchor, new Slot(240, 80, 60, 36)), 640, 320)));
        check("窗口太窄时不越界", MenuLayout.findSlot(menu, 338, 320) == null);
        check("窗口太矮时不越界", MenuLayout.findSlot(menu, 640, 101) == null);
        check("无空位时保留快捷键", MenuLayout.findSlot(List.of(anchor, target), 640, 123) == null);
        check("无有效锚点时不遮挡其他控件", MenuLayout.findSlot(List.of(folder), 640, 320) == null
                && MenuLayout.findSlot(List.of(new Slot(12, 74, 0, 20)), 640, 320) == null);
    }

    // ------------------------------------------------------------------
    // 文件任务 id + 未加载投影的文件往返
    // ------------------------------------------------------------------

    private static void checkFileTaskId() {
        check("短路径直接拼成 id", "file:城堡/主塔.litematic".equals(FileTaskId.of("城堡/主塔.litematic")));
        check("Windows 反斜杠被统一", FileTaskId.of("城堡\\主塔.litematic")
                .equals(FileTaskId.of("城堡/主塔.litematic")));
        check("大小写不敏感（Windows 文件系统）",
                FileTaskId.of("Tower.LITEMATIC").equals(FileTaskId.of("tower.litematic")));
        check("开头的 ./ 被去掉", "file:a.litematic".equals(FileTaskId.of("./a.litematic")));
        check("开头的斜杠被去掉", "file:a/b.litematic".equals(FileTaskId.of("/a/b.litematic")));

        String deep = "很深的一层目录/".repeat(20) + "塔.litematic";
        String longId = FileTaskId.of(deep);
        check("超长路径换成摘要", longId.length() <= FileTaskId.MAX_LENGTH && longId.length() > 0);
        check("摘要稳定（同一文件永远同一个 id）", longId.equals(FileTaskId.of(deep)));
        check("不同文件摘要不同", !longId.equals(FileTaskId.of(deep + "x")));

        String fileId = FileTaskId.of("a/b.litematic");
        StockpileState state = new StockpileState();
        check("服务端原样接受文件任务 id", fileId.equals(state.ensureTask(fileId).id));
        check("file: 前缀不算空 id", !fileId.equals(state.ensureTask("").id));

        check("displayName 去掉扩展名", "主塔".equals(FileTaskId.displayName("主塔.litematic")));
        check("displayName 对无扩展名原样返回", "abc".equals(FileTaskId.displayName("abc")));
        check("空路径也能生成合法 id", "file:".equals(FileTaskId.of(null)));
    }

    // ------------------------------------------------------------------
    // 文件名处理（从路径里取文件名给界面显示）
    // ------------------------------------------------------------------

    private static void checkFileName() {
        check("取最后一段（正斜杠）", "a.litematic".equals(FileName.fromPath("dir/sub/a.litematic")));
        check("取最后一段（反斜杠）", "a.litematic".equals(FileName.fromPath("C:\\x\\y\\a.litematic")));
        check("没有目录时原样返回", "a.litematic".equals(FileName.fromPath("a.litematic")));
        check("两侧空格被去掉", "a.litematic".equals(FileName.fromPath("  dir/a.litematic  ")));
        check("null 返回空串", FileName.fromPath(null).isEmpty());
        check("空白返回空串", FileName.fromPath("   ").isEmpty());

        check("超长文件名中间省略", FileName.shorten("abcdefghij.litematic", 10).contains("…"));
        check("超长文件名截断后长度不超标", FileName.shorten("abcdefghij.litematic", 10).length() == 10);
        check("不超长时原样返回", "a.litematic".equals(FileName.shorten("a.litematic", 40)));
        check("null 文件名返回空串", FileName.shorten(null, 10).isEmpty());

        check("sameText 忽略大小写和空格", FileName.sameText(" 主塔.LITEMATIC ", "主塔.litematic"));
        check("sameText 对 null 返回 false", !FileName.sameText(null, "a"));
    }

    // ------------------------------------------------------------------
    // 认领文字（把认领人名字渲染成人能读的字符串）
    // ------------------------------------------------------------------

    private static void checkClaimText() {
        List<Board.Claim> none = List.of();
        check("没人认领时 inline 为空", ClaimText.inline(none, 3).isEmpty());
        check("null 也不崩", ClaimText.inline(null, 3).isEmpty());

        // HUD 上只看自己那一条
        List<Board.Claim> mixed = List.of(new Board.Claim("Steve", 2000), new Board.Claim("Alex", 1500));
        check("HUD：自己认领了就显示「我 N」", "我 2,000".equals(ClaimText.self(mixed, "Steve")));
        check("HUD：别人认领的不显示", ClaimText.self(mixed, "Bob").isEmpty());
        check("HUD：没人认领时为空", ClaimText.self(none, "Steve").isEmpty());
        check("HUD：null 名单为空", ClaimText.self(null, "Steve").isEmpty());
        check("HUD：null 玩家名为空", ClaimText.self(mixed, null).isEmpty());
        check("HUD：空玩家名为空", ClaimText.self(mixed, "").isEmpty());

        List<Board.Claim> one = List.of(new Board.Claim("Steve", 2000));
        check("一个人：名字 + 数量", "Steve 2,000".equals(ClaimText.inline(one, 3)));

        List<Board.Claim> two = List.of(new Board.Claim("Steve", 2000), new Board.Claim("Alex", 1500));
        check("两个人用 · 分开", "Steve 2,000 · Alex 1,500".equals(ClaimText.inline(two, 3)));
        check("限制 1 个人时收尾写等N人", "Steve 2,000 等2人".equals(ClaimText.inline(two, 1)));

        List<Board.Claim> three = List.of(
                new Board.Claim("Steve", 2000), new Board.Claim("Alex", 1500), new Board.Claim("张三", 300));
        check("三个人全列出来", "Steve 2,000 · Alex 1,500 · 张三 300".equals(ClaimText.inline(three, 5)));
        check("只列两个人时提示还有几个人",
                ClaimText.inline(three, 2).endsWith("等3人"));
        check("中文名字不会被截断成乱码", ClaimText.inline(three, 5).contains("张三 300"));

        check("合计认领数量", ClaimText.total(three) == 3800);
        check("合计对 null 返回 0", ClaimText.total(null) == 0);

        List<String> lines = ClaimText.lines(two);
        check("明细行数等于认领人数", lines.size() == 2);
        check("明细行包含名字和数量", lines.get(0).contains("Steve") && lines.get(0).contains("2,000"));
        check("没人认领时明细为空", ClaimText.lines(none).isEmpty());

        check("千分位格式化", "1,234,567".equals(ClaimText.count(1234567L)));
        check("小数字不加分隔", "0".equals(ClaimText.count(0L)));
    }

    // ------------------------------------------------------------------
    // HUD 排序：自己认领的排最前
    // ------------------------------------------------------------------

    private static void checkHudOrder() {
        var both = new Board.KindCounts(3, 2, 2, 2);
        check("双页未齐，建筑页只画建筑进度", !HudOrder.useFillProgress(false, true, true, both));
        check("双页未齐，填充页只画填充进度", HudOrder.useFillProgress(true, true, true, both));
        check("建筑收齐后跟随填充", HudOrder.useFillProgress(false, false, true, both));
        check("填充收齐后跟随建筑", !HudOrder.useFillProgress(true, true, false, both));
        check("全部完成时仍显示选择页", HudOrder.useFillProgress(true, false, false, both)
                && !HudOrder.useFillProgress(false, false, false, both));
        check("无填充时只画建筑进度", !HudOrder.useFillProgress(true, false, false, new Board.KindCounts(1,1,0,0)));
        check("仅填充时只画填充进度", HudOrder.useFillProgress(false, false, false, new Board.KindCounts(1,0,1,0)));
        Board.Row stone = new Board.Row("minecraft:stone", 1000, 100, List.of(new Board.Claim("Steve", 300)));
        Board.Row glass = new Board.Row("minecraft:glass", 500, 0, List.of(new Board.Claim("Alex", 200)));
        Board.Row dirt = new Board.Row("minecraft:dirt", 800, 0, List.of());
        Board.Row stick = new Board.Row("minecraft:stick", 64, 0,
                List.of(new Board.Claim("Steve", 10), new Board.Claim("Alex", 5)));

        List<Board.Row> sorted = List.of(dirt, stone, glass, stick);

        List<Board.Row> mineFirst = HudOrder.claimsFirst(sorted, "Steve");
        check("自己认领的两种材料被提到前面", mineFirst.get(0) == stone && mineFirst.get(1) == stick);
        check("剩下两种保持原顺序", mineFirst.get(2) == dirt && mineFirst.get(3) == glass);
        check("总行数不变（只是重排）", mineFirst.size() == sorted.size());

        List<Board.Row> notMine = HudOrder.claimsFirst(sorted, "Bob");
        check("我没认领时顺序不动", notMine == sorted);

        check("空名字时顺序不动", HudOrder.claimsFirst(sorted, "") == sorted);
        check("null 名字时顺序不动", HudOrder.claimsFirst(sorted, null) == sorted);
        check("空列表不会崩", HudOrder.claimsFirst(List.of(), "Steve").isEmpty());
        check("null 列表返回空", HudOrder.claimsFirst(null, "Steve").isEmpty());

        check("统计我认领了几种材料", HudOrder.claimedKinds(sorted, "Steve") == 2);
        check("别人认领的不算我的", HudOrder.claimedKinds(sorted, "Bob") == 0);

        // 「只看自己认领的」模式
        List<Board.Row> onlyMine = HudOrder.claimsOnly(sorted, "Steve");
        check("只看认领：只剩我认领的两项", onlyMine.size() == 2 && onlyMine.get(0) == stone && onlyMine.get(1) == stick);
        check("只看认领：保持原顺序", onlyMine.get(0) == stone && onlyMine.get(1) == stick);
        check("只看认领：我一项都没认领时为空", HudOrder.claimsOnly(sorted, "Bob").isEmpty());
        check("只看认领：空名字返回空", HudOrder.claimsOnly(sorted, "").isEmpty());
        check("只看认领：null 名字返回空", HudOrder.claimsOnly(sorted, null).isEmpty());
        check("只看认领：null 列表返回空", HudOrder.claimsOnly(null, "Steve").isEmpty());

        var team = new Board();
        var shares = List.of(new Board.Claim("Alex",2), new Board.Claim("Steve",6));
        team.rows.add(new Board.Row("stone",8,0,shares));
        team.fillRows.add(new Board.Row("wood",8,0,shares));
        team.rows.add(new Board.Row("sand",8,0,shares));
        team.ignored.add("sand");
        Board view = team.displayWithCarried("Alex", Map.of("stone",1,"wood",2));
        var mine = HudOrder.myShare(view,"Alex");
        check("个人HUD只显示本人2个份额，缺1个进度50%", mine.rows.size()==1 && mine.totalNeed()==2
                && mine.totalMissing()==1 && mine.summary().progress()==0.5 && mine.summary().fillProgress()==1.0);
        check("本人填充已齐不影响团队剩余6个", mine.pendingFillByNeed().isEmpty() && view.fillTotalMissing()==6
                && view.summary().fillTotalMissing()==6 && view.summary().progress()==0.125 && !view.allComplete());
        check("无认领者不显示个人份额", HudOrder.myShare(view,"Pat").isEmpty());
        team.rows.set(0, new Board.Row("stone",8,7,shares));
        check("个人缺口不超过仓库剩余缺口", HudOrder.myShare(team,"Alex").totalMissing()==1
                && HudOrder.myShare(team.displayWithCarried("Alex",Map.of("stone",1)), "Alex").totalMissing()==0);
    }

    // ------------------------------------------------------------------
    // 潜影盒换算
    // ------------------------------------------------------------------

    private static void checkBoxMath() {
        for (String id : List.of("minecraft:powder_snow_bucket", "minecraft:lava_bucket", "minecraft:water_bucket")) {
            for (int n : new int[]{0, 1, 9, 26, 27, 28, 64, 1728}) {
                String expected = ItemIds.count(n) + " 桶";
                check(id + " 两种 HUD 模式和详情均为 " + expected,
                        expected.equals(MaterialAmounts.hud(id, n, true, 1))
                        && expected.equals(MaterialAmounts.hud(id, n, false, 1))
                        && expected.equals(MaterialAmounts.hud(id, n, true, 64))
                        && expected.equals(MaterialAmounts.count(id, n)));
            }
            var claims = List.of(new Board.Claim("Steve", 9));
            check(id + " 认领也显示桶数", ClaimText.inline(claims, 1, id).equals("Steve 9 桶")
                    && ClaimText.lines(claims, id).equals(List.of("· Steve 认领 9 桶")));
        }
        check("只对指定三种桶换单位", !MaterialAmounts.isBucket("minecraft:bucket")
                && !MaterialAmounts.isBucket("minecraft:milk_bucket")
                && !MaterialAmounts.isBucket("minecraft:cod_bucket")
                && !MaterialAmounts.isBucket("other:water_bucket")
                && MaterialAmounts.isBucket("minecraft:water_bucket#abcdef01"));
        var water = new Board.Row("minecraft:water_bucket", 12, 3, List.of());
        var snow = new Board.Row("minecraft:powder_snow_bucket", 27, 0, List.of());
        var lava = new Board.Row("minecraft:lava_bucket", 64, 60, List.of());
        var stone = new Board.Row("minecraft:stone", 1729, 1, List.of());
        var allBuckets = MaterialAmounts.totals(List.of(water, snow), List.of(lava), true, id -> 1);
        check("建筑与填充共缺 40 桶", allBuckets.missing().equals("40 桶") && allBuckets.required().equals("103 桶"));
        var mixed = MaterialAmounts.totals(List.of(stone), List.of(water), true, id -> 64);
        check("盒数汇总不重复计算桶", mixed.missing().equals("1 盒 + 9 桶") && mixed.required().equals("2 盒 + 12 桶"));
        var raw = MaterialAmounts.totals(List.of(water), List.of(stone), false, id -> 64);
        check("个数汇总单列桶数", raw.missing().equals("1,728 个 + 9 桶"));
        check("普通材料继续按组显示", "9 组".equals(MaterialAmounts.hud("minecraft:stone", 576, true, 64)));
        check("空桶继续按每组 16 个显示", "2 组".equals(MaterialAmounts.hud("minecraft:bucket", 32, true, 16)));

        check("一盒 = 27 格 × 64", BoxMath.capacity(64) == 1728);
        check("一盒 = 27 格 × 16（末影珍珠）", BoxMath.capacity(16) == 432);
        check("一盒 = 27 格 × 1（工具）", BoxMath.capacity(1) == 27);
        check("堆叠上限 0 也当 1 处理", BoxMath.capacity(0) == 27);

        check("0 个不需要盒", BoxMath.boxesFor(0, 64) == 0);
        check("负数按 0", BoxMath.boxesFor(-100, 64) == 0);
        check("1 个也要 1 盒", BoxMath.boxesFor(1, 64) == 1);
        check("刚好一盒还是 1 盒", BoxMath.boxesFor(1728, 64) == 1);
        check("多一个就要 2 盒", BoxMath.boxesFor(1729, 64) == 2);
        check("9000 个石头 = 6 盒（向上取整）", BoxMath.boxesFor(9000, 64) == 6);
        check("堆叠 1 的物品按 27 一盒", BoxMath.boxesFor(28, 1) == 2);
        check("超大数量不溢出", BoxMath.boxesFor(Long.MAX_VALUE, 1) > 0);

        check("够一盒时显示「N 盒」", "1 盒".equals(BoxMath.format(1728, 64)));
        check("满盒 + 组 + 个 拆开显示", "5 盒 + 5 组 + 40 个".equals(BoxMath.format(9000, 64)));
        check("正好满盒不写余数", "6 盒".equals(BoxMath.format(6 * 1728L, 64)));
        check("只差几组时只写组", "1 组".equals(BoxMath.format(64, 64)));
        check("只差几个时只写个", "30 个".equals(BoxMath.format(30, 64)));
        check("差满盒 + 零头", "1 盒 + 30 个".equals(BoxMath.format(1728 + 30, 64)));
        check("差满盒 + 整组", "1 盒 + 2 组".equals(BoxMath.format(1728 + 128, 64)));
        check("0 个显示 0", "0".equals(BoxMath.format(0, 64)));
        check("末影珍珠 500 个 = 1 盒 + 4 组 + 4 个", "1 盒 + 4 组 + 4 个".equals(BoxMath.format(500, 16)));
        check("堆叠 1 的工具直接按个算", "1 盒 + 1 个".equals(BoxMath.format(28, 1)));
        check("刚好一盒工具", "1 盒".equals(BoxMath.format(27, 1)));

        // HUD 的紧凑写法：最多两段，和投影材料列表一个感觉但不长
        check("整组以下直接给个数", "8".equals(BoxMath.compact(8, 64)));
        check("不够一盒给组+个", "2 组 + 24".equals(BoxMath.compact(152, 64)));
        check("整盒只写盒", "3 盒".equals(BoxMath.compact(3 * 1728, 64)));
        check("整盒带余数最多两段", "3 盒 + 40".equals(BoxMath.compact(3 * 1728 + 40, 64)));
        check("不可堆叠物品按盒算", "1 盒 + 1".equals(BoxMath.compact(28, 1)));
        check("0 就是 0", "0".equals(BoxMath.compact(0, 64)));
    }

    // ------------------------------------------------------------------
    // 批量认领计算（多选后一键认领）
    // ------------------------------------------------------------------

    private static com.google.gson.JsonArray requestRows(String json) {
        return com.google.gson.JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("items");
    }

    private static void checkLargeSelection() {
        for (boolean fill : new boolean[]{false, true}) {
            String list = fill ? ClientOps.LIST_FILL : ClientOps.LIST_BLOCK;
            for (int size : new int[]{64, 65, 124, 513, 6000}) {
                String label = list + " " + size + " 项";
                TaskData task = new TaskData();
                task.id = "warehouse";
                var needs = fill ? task.fillRequired : task.required;
                for (int i = 0; i < size; i++) needs.put("example:item_" + i, 3);
                needs.put("example:ignored", 3);
                needs.put("example:done", 3);
                task.stored.put("example:done", 3);
                task.setIgnored(list, "example:ignored", true);
                Board board = task.snapshot();
                var rows = board.missingRows(fill, fill ? board.sortedFillDisplay() : board.sortedForDisplay());
                var claims = ClaimPlanner.planFill(rows, "Steve");
                String tail = "example:item_" + (size - 1);
                check(label + " 全选含末行且排除已完成和忽略项", rows.size() == size && claims.size() == size
                        && claims.get(tail) == 3 && !claims.containsKey("example:done") && !claims.containsKey("example:ignored"));
                check(label + " 所选与全部一致", claims.equals(ClaimPlanner.planFillMissing(rows, "Steve"))
                        && ClaimPlanner.planAdd(rows, "Steve", 1).size() == size);
                String request = ClientOps.claimBatch(task.id, list, claims);
                var old = ListBatches.plan(request, false);
                check(label + " 旧服拆包兼容", old.size() == (size + 63) / 64
                        && old.stream().allMatch(p -> Payloads.fitsRequest(p,Payloads.MAX_JSON) && requestRows(p).size() <= 64)
                        && old.stream().mapToInt(p -> requestRows(p).size()).sum() == size);
                check(label + " 新版整单", ListBatches.plan(request, true).equals(List.of(request)));
                var result = StockpileServer.applyClaims(task, list, "Steve", requestRows(transfer(request, true, true)));
                check(label + " 实际服务端认领到末行", result.applied() == size && result.firstError() == null
                        && task.claimedBy(list, tail, "Steve") == 3);
                var selected = task.snapshot();
                var releases = ClaimPlanner.planRelease(fill ? selected.fillRows : selected.rows, "Steve");
                var release = ClientOps.claimBatch(task.id, list, releases);
                int cancelled = 0;
                for (String part : ListBatches.plan(release, false)) {
                    cancelled += StockpileServer.applyClaims(task, list, "Steve", requestRows(part)).applied();
                }
                check(label + " 完整撤销", cancelled == size && task.claimedBy(list, tail, "Steve") == 0);
                if (size == 6000) {
                    var ignore = ClientOps.ignore(task.id, list, new ArrayList<>(claims.keySet()), true);
                    var parts = ListBatches.plan(ignore, false);
                    check(label + " 忽略清单旧服按字节分包", parts.size() > 1
                            && parts.stream().allMatch(p -> Payloads.fitsRequest(p, Payloads.MAX_JSON))
                            && parts.stream().mapToInt(p -> requestRows(p).size()).sum() == size);
                    check(label + " 忽略清单新版无损还原", transfer(ignore,true,true).equals(ignore));
                }
            }
        }
        check("认领分包通道不接受删除和新建任务", !ListBatches.supported("delete") && !ListBatches.supported("task"));
        TaskData shared = new TaskData();
        shared.required.put("example:first", 3);
        shared.required.put("example:last", 3);
        shared.setClaim(ClientOps.LIST_BLOCK, "example:first", "Other", 3);
        var partial = new LinkedHashMap<String, Integer>();
        partial.put("example:first", 3);
        partial.put("example:last", 3);
        var result = StockpileServer.applyClaims(shared, ClientOps.LIST_BLOCK, "Steve",
                requestRows(ClientOps.claimBatch("test", partial)));
        check("多人冲突保留他人认领并继续到末行", result.firstError() != null && result.applied() == 1
                && shared.claimedBy("example:first","Other") == 3 && shared.claimedBy("example:last","Steve") == 3);
        var variants = new ArrayList<String>();
        for (int i = 0; i < 300; i++) variants.add("example:id_" + i + "种".repeat(40));
        var grouped = ListBatches.plan(ClientOps.ignore("test", variants, true), false);
        check("旧服按 UTF-8 字节拆分且不丢品种", grouped.size() == 2
                && grouped.stream().allMatch(p -> Payloads.fitsRequest(p,Payloads.MAX_JSON))
                && grouped.stream().mapToInt(p -> requestRows(p).size()).sum() == 300);
        check("旧服单行超长时不发送半张清单", ListBatches.plan(
                ClientOps.ignore("test", List.of("one", "x".repeat(32000)), true), false).isEmpty());
        Board b = new Board();
        b.id = "warehouse";
        b.dim = "minecraft:overworld";
        b.hasBox = true;
        b.box = new int[]{-16,-10,-5,20,64,5};
        var region = new WarehouseHighlight.Region(b);
        check("高亮只包含框选范围及其边界", region.contains(-16,-10,-5) && region.contains(20,64,5)
                && region.contains(0,5,0) && !region.contains(-17,5,0) && !region.contains(20,65,5)
                && !region.contains(1,1,6));
        check("维度变化停止高亮", region.matches(b,b.dim) && !region.matches(b,"minecraft:the_nether"));
        b.id = "other";
        check("切换任务停止高亮", !region.matches(b,b.dim));
        b.id = "warehouse";
        b.box[3]++;
        check("重新框选停止高亮", !region.matches(b,b.dim));
    }

    private static void checkClaimPlanner() {
        // 石头：需求 1000，已认领 我 200 + Alex 300 → 我最多能到 700
        Board.Row stone = new Board.Row("minecraft:stone", 1000, 0,
                List.of(new Board.Claim("Steve", 200), new Board.Claim("Alex", 300)));
        // 玻璃：没人认领，需求 64
        Board.Row glass = new Board.Row("minecraft:glass", 64, 0, List.of());
        // 圆石：我一个人认领满了
        Board.Row cobble = new Board.Row("minecraft:cobblestone", 500, 0,
                List.of(new Board.Claim("Steve", 500)));
        List<Board.Row> rows = List.of(stone, glass, cobble);

        check("单项可用额度 = 需求 - 别人认领", ClaimPlanner.allowedFor(stone, "Steve") == 700);
        check("没人认领时额度就是需求", ClaimPlanner.allowedFor(glass, "Steve") == 64);
        check("自己认领满时额度等于自己已认领", ClaimPlanner.allowedFor(cobble, "Steve") == 500);

        java.util.Map<String, Integer> add = ClaimPlanner.planAdd(rows, "Steve", 100);
        check("批量 +100 只包含有变化的项", add.size() == 2 && !add.containsKey("minecraft:cobblestone"));
        check("批量 +100：石头 200→300", add.get("minecraft:stone") == 300);
        check("批量 +100：玻璃 0→64（不足 100 直接到上限）", add.get("minecraft:glass") == 64);

        java.util.Map<String, Integer> fill = ClaimPlanner.planFill(rows, "Steve");
        check("认领全部缺口：石头到 700", fill.get("minecraft:stone") == 700);
        check("认领全部缺口：满额项不重复提交", !fill.containsKey("minecraft:cobblestone"));

        // 一键认领全部材料（不用先选，按缺口算）
        java.util.Map<String, Integer> allPlan = ClaimPlanner.planFillMissing(rows, "Steve");
        check("一键认领覆盖所有还缺的行", allPlan.size() == 2
                && allPlan.containsKey("minecraft:stone")
                && allPlan.containsKey("minecraft:glass"));
        check("一键认领按缺口算（已有 800 时只认 200 的缺）",
                ClaimPlanner.planFillMissing(List.of(
                        new Board.Row("minecraft:stone", 1000, 800, List.of())), "Steve")
                        .get("minecraft:stone") == 200);
        check("已收齐的行不再认领", ClaimPlanner.planFillMissing(List.of(
                new Board.Row("minecraft:glass", 64, 64, List.of())), "Steve").isEmpty());
        check("缺口全被别人认领后一键认领没有变化", ClaimPlanner.planFillMissing(List.of(
                new Board.Row("minecraft:stone", 1000, 0, List.of(
                        new Board.Claim("Steve", 200), new Board.Claim("Alex", 800)))), "Steve").isEmpty());
        check("我已认领的部分不会被重复认领", ClaimPlanner.planFillMissing(List.of(
                new Board.Row("minecraft:stone", 1000, 0, List.of(
                        new Board.Claim("Steve", 200), new Board.Claim("Alex", 300)))), "Steve")
                .get("minecraft:stone") == 700);

        java.util.Map<String, Integer> release = ClaimPlanner.planRelease(rows, "Steve");
        check("批量撤销只包含我认领过的项", release.size() == 2
                && release.get("minecraft:stone") == 0 && release.get("minecraft:cobblestone") == 0);
        check("批量撤销不含我没认领的玻璃", !release.containsKey("minecraft:glass"));

        check("没选任何材料时计划为空", ClaimPlanner.planAdd(List.of(), "Steve", 100).isEmpty());
        check("null 列表返回空计划", ClaimPlanner.planFill(null, "Steve").isEmpty());
        check("非正数增量不产生变化", ClaimPlanner.planAdd(rows, "Steve", 0).isEmpty());
        check("别人认领时按别人的额度算", ClaimPlanner.planFill(rows, "Alex").get("minecraft:stone") == 1000 - 200);

        checkLargeSelection();
    }

    // ------------------------------------------------------------------
    // 客户端配置默认值
    // ------------------------------------------------------------------

    private static void checkClientDefaults() {
        var config = cn.materialstockpile.client.ClientConfig.get();
        check("高亮快捷键默认未绑定", "".equals(config.highlightKey));
        check("默认打开面板键 = M,Z", "M,Z".equals(config.openKey));
        check("默认框选仓库键 = LEFT_SHIFT,C", "LEFT_SHIFT,C".equals(config.regionKey));
        check("默认打开配置键 = M,X", "M,X".equals(config.configsKey));
        check("三个键位不能重复", !config.openKey.equals(config.regionKey)
                && !config.openKey.equals(config.configsKey)
                && !config.configsKey.equals(config.regionKey));
        check("默认 HUD 贴右下角", HudAnchor.BOTTOM_RIGHT.equals(config.hudAnchor));
        check("默认按潜影盒计", "boxes".equals(config.hudCountMode));
        check("默认 HUD 只看自己认领的", config.hudOnlyMyClaims);
        check("默认把背包也算进已收集", config.countCarried);
        check("默认把容器填充物算进备货", config.countContainerContents);

        // 老配置升级：只有「还是老默认值」的才换，自定义的不动
        check("老默认 F9 升级成 M,Z",
                "M,Z".equals(cn.materialstockpile.client.ClientConfig.migrateKey("F9", "F9", "M,Z")));
        check("上一版默认 M,C 也升级成 M,Z",
                "M,Z".equals(cn.materialstockpile.client.ClientConfig.migrateKey("M,C", "M,C", "M,Z")));
        check("老默认 F8 升级成 左Shift+C",
                "LEFT_SHIFT,C".equals(cn.materialstockpile.client.ClientConfig.migrateKey("F8", "F8", "LEFT_SHIFT,C")));
        check("玩家自定义的键不动",
                "LEFT_ALT+X".equals(cn.materialstockpile.client.ClientConfig.migrateKey("LEFT_ALT+X", "F9", "M,Z")));
        check("空键位填成新默认",
                "M,Z".equals(cn.materialstockpile.client.ClientConfig.migrateKey("", "F9", "M,Z")));

        // 键位展示：英文键名换成中文
        check("键位展示好读", "左Shift + C".equals(cn.materialstockpile.client.Keybinds.pretty("LEFT_SHIFT + C")));
    }

    // ------------------------------------------------------------------
    // QuickCraft 的自动收集联动
    // ------------------------------------------------------------------

    private static void checkQuickCraft() {
        // 1) 我们自己的换算逻辑
        Board.Row stone = new Board.Row("minecraft:stone", 1000, 200, List.of());
        Board.Row done = new Board.Row("minecraft:glass", 64, 64, List.of());
        Board.Row dirt = new Board.Row("minecraft:dirt", 50, 0, List.of());
        List<Board.Row> rows = List.of(stone, done, dirt);

        java.util.Map<String, Integer> missing = CollectDemand.missingByItem(rows);
        check("只挑还缺的物品", missing.size() == 2 && !missing.containsKey("minecraft:glass"));
        check("缺口数字正确", missing.get("minecraft:stone") == 800 && missing.get("minecraft:dirt") == 50);
        check("有缺口时 hasDemand 为真", CollectDemand.hasDemand(rows));
        check("全齐时 hasDemand 为假", !CollectDemand.hasDemand(List.of(done)));
        check("空板没有需求", CollectDemand.missingByItem(List.of()).isEmpty());
        check("null 也不崩", CollectDemand.missingByItem(null).isEmpty());

        List<Board.Row> many = new ArrayList<>();
        for (int i = 0; i < 6000; i++) {
            many.add(new Board.Row("minecraft:test_" + i, 10, 0, List.of()));
        }
        check("自动收集不截断第64项之后的材料", CollectDemand.missingByItem(many).size()==6000);
        Board longBoard = new Board();
        longBoard.rows.addAll(many);
        check("6000行收集目标保留末项",CollectDemand.collectTargets(longBoard,"Alex",false,true,false)
                .get("minecraft:test_5999")==10);

        // 2) 我们 mixin 的注入点（字节码里读，不依赖 QuickCraft 在不在）
        checkMixin("cn/materialstockpile/mixin/MixinQuickCraftMaterialLists.class",
                "com.yiyihehe.quickcraft.litematica.QuickLitematicaMaterialLists",
                Map.of("getVisibleMaterialRequests", "RETURN", "hasVisibleMaterialLists", "RETURN"));
        check("QuickCraft mixin 配置已打进包里",
                VerifyMod.class.getClassLoader().getResource("material_stockpile.quickcraft.mixins.json") != null);

        // 3) QuickCraft 在不在：在就核对它这一版的接口没变
        Class<?> lists;
        try {
            lists = Class.forName("com.yiyihehe.quickcraft.litematica.QuickLitematicaMaterialLists",
                    false, VerifyMod.class.getClassLoader());
        } catch (Throwable t) {
            print("[SKIP] 没装 QuickCraft，跳过接口核对（mixin 注入点上面已验）");
            return;
        }
        try {
            check("QuickCraft 有 getVisibleMaterialRequests(Player)",
                    lists.getMethod("getVisibleMaterialRequests",
                            net.minecraft.world.entity.player.Player.class) != null);
            check("QuickCraft 有 hasVisibleMaterialLists(Player)",
                    lists.getMethod("hasVisibleMaterialLists",
                            net.minecraft.world.entity.player.Player.class) != null);

            Class<?> request = Class.forName("com.yiyihehe.quickcraft.QuickMaterialCollector$MaterialRequest",
                    false, VerifyMod.class.getClassLoader());
            check("MaterialRequest 构造器 (ItemStack,int)",
                    request.getConstructor(ItemStack.class, int.class) != null);
            check("MaterialRequest 有 stack()", request.getMethod("stack") != null);
            check("MaterialRequest 有 count()", request.getMethod("count") != null);
            var bridge = cn.materialstockpile.client.QuickCraftBridge.class.getDeclaredMethod(
                    "appendTargets", List.class, Board.class, Map.class);
            bridge.setAccessible(true);
            TaskData task = new TaskData();
            task.importNeeds(Map.of("minecraft:stone", 64), Map.of("minecraft:apple", 5), 3);
            task.stored.put("minecraft:stone", 32);
            Board beforeBag = task.snapshot();
            Map<String, Integer> targets = CollectDemand.warehouseTargets(beforeBag);
            task.setClaim("minecraft:stone", "Bag", 20);
            beforeBag = task.snapshot().displayWithCarried("Bag", Map.of("minecraft:stone", 20));
            check("QuickCraft 接收仓库缺口，背包只由收集器扣一次",
                    targets.get("minecraft:stone") == 160 && beforeBag.totalMissing() == 140);
            List<Object> requests = new ArrayList<>();
            requests.add(request.getConstructor(ItemStack.class, int.class).newInstance(new ItemStack(Items.STONE), 64));
            bridge.invoke(null, requests, beforeBag, targets);
            check("真实 QuickCraft 已有一份请求时只补差额",
                    requests.size() == 3 && (int) request.getMethod("count").invoke(requests.get(1)) == 96);
            check("真实 QuickCraft 收到三份填充物",
                    (int) request.getMethod("count").invoke(requests.get(2)) == 15);
            bridge.invoke(null, requests, beforeBag, targets);
            check("再次合并没有重复请求", requests.size() == 3);
        } catch (Throwable t) {
            check("QuickCraft 接口核对未抛异常", false);
            print("        " + t);
        }
    }

    // ------------------------------------------------------------------
    // 大箱子的库存实际存放在两个方块实体中。
    private static void checkChestHalves() {
        FakeWarehouse world = new FakeWarehouse();
        BlockPos left = new BlockPos(15, 64, 3), right = new BlockPos(16, 64, 3);
        world.stone(left, 13);
        world.stone(right, 21);
        TaskData task = warehouse(15,64,3,16,64,3);
        task.scan.tick(world, task, 10, 4);
        check("跨区块双箱左右两半各计一次", task.stored.get("minecraft:stone") == 34 && world.reads == 2);
        world.stone(left, 10);
        world.stone(right, 24);
        task.scan.markChanged(left);
        task.scan.markChanged(right);
        task.scan.tick(world, task, 10, 4);
        check("模拟漏斗转移，两个位置一起结算，库存总数不变", task.stored.get("minecraft:stone") == 34
                && task.version == 1 && world.reads == 4);
        world.stone(right, 29);
        task.scan.markChanged(right);
        task.scan.tick(world, task, 10, 4);
        check("右半箱变化时只读右半", task.stored.get("minecraft:stone") == 39 && world.reads == 5);
        TaskData half = warehouse(15,64,3,15,64,3);
        half.scan.tick(world, half, 10, 4);
        check("只框半箱时不读取选区外方块", half.stored.get("minecraft:stone") == 10 && world.reads == 6);

        String stone = "minecraft:stone";
        TaskData split = warehouse(15,64,3,16,64,3);
        split.required.put(stone, 36);
        world.stone(left, 13);
        world.stone(right, 21);
        split.scan.tick(world, split, 10, 4);
        long version = split.version;
        int reads = world.reads;
        split.dirty = false;
        world.stone(left, 10);
        world.stone(right, 24);
        split.scan.markChanged(right);
        split.scan.markChanged(left);
        split.scan.tick(world, split, 1, 4);
        check("先读转入箱不能把34临时算成37并提前打勾", world.reads == reads + 1 && split.stored.get(stone) == 34
                && split.missingTotal() == 2 && !split.dirty && split.version == version);
        split.scan.tick(world, split, 1, 4);
        check("跨刻转移整批结算，无额外库存版本", world.reads == reads + 2 && split.stored.get(stone) == 34
                && !split.dirty && split.version == version);

        world.stone(right, 25);
        split.scan.markChanged(right);
        split.scan.markChanged(left);
        split.scan.tick(world, split, 1, 4);
        world.stone(right, 26);
        split.scan.markChanged(right);
        split.scan.tick(world, split, 1, 4);
        check("批尾未变也发布批首变化，后续写入不阻塞结算", split.stored.get(stone) == 35 && split.version == version + 1);
        split.scan.tick(world, split, 1, 4);
        check("持续写入留给下一批，最终库存与实际一致", split.stored.get(stone) == 36 && split.version == version + 2);
    }

    // 滚动条拖动换算
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 容器填充物：投影里容器要装的东西也算材料
    // ------------------------------------------------------------------

    private static void checkContainerNeeds() {
        net.minecraft.nbt.ListTag items = new net.minecraft.nbt.ListTag();
        items.add(itemEntry("minecraft:stone", 64));
        items.add(itemEntry("minecraft:glass", 16));
        net.minecraft.nbt.CompoundTag chest = new net.minecraft.nbt.CompoundTag();
        chest.put("Items", items);
        Map<String, Integer> out = new LinkedHashMap<>();
        ContainerNeeds.countBlockEntity(chest, out);
        check("箱子里的材料被统计", out.getOrDefault("minecraft:stone", 0) == 64
                && out.getOrDefault("minecraft:glass", 0) == 16);

        // 发射器 / 投掷器 / 漏斗：和箱子一样是 Items 列表
        for (String kind : new String[]{"dispenser", "dropper", "hopper"}) {
            net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
            list.add(itemEntry("minecraft:arrow", 32));
            net.minecraft.nbt.CompoundTag be = new net.minecraft.nbt.CompoundTag();
            be.putString("id", "minecraft:" + kind);
            be.put("Items", list);
            Map<String, Integer> counted = new LinkedHashMap<>();
            ContainerNeeds.countBlockEntity(be, counted);
            check(kind + " 里的物品也统计", counted.getOrDefault("minecraft:arrow", 0) == 32);
        }

        // 装饰陶罐 / 讲台：单件物品的方块实体
        net.minecraft.nbt.CompoundTag pot = new net.minecraft.nbt.CompoundTag();
        pot.putString("id", "minecraft:decorated_pot");
        net.minecraft.nbt.CompoundTag potItem = new net.minecraft.nbt.CompoundTag();
        potItem.putString("id", "minecraft:wheat");
        potItem.putInt("count", 8);
        pot.put("item", potItem);
        Map<String, Integer> potOut = new LinkedHashMap<>();
        ContainerNeeds.countBlockEntity(pot, potOut);
        check("装饰陶罐里的东西也统计", potOut.getOrDefault("minecraft:wheat", 0) == 8);

        net.minecraft.nbt.CompoundTag lectern = new net.minecraft.nbt.CompoundTag();
        lectern.putString("id", "minecraft:lectern");
        net.minecraft.nbt.CompoundTag book = new net.minecraft.nbt.CompoundTag();
        book.putString("id", "minecraft:writable_book");
        book.putInt("count", 1);
        lectern.put("Book", book);
        Map<String, Integer> lecternOut = new LinkedHashMap<>();
        ContainerNeeds.countBlockEntity(lectern, lecternOut);
        check("讲台上的书也统计", lecternOut.getOrDefault("minecraft:writable_book", 0) == 1);

        // 模组容器：inventory 列表里直接放物品栈
        net.minecraft.nbt.CompoundTag modded = new net.minecraft.nbt.CompoundTag();
        modded.putString("id", "somemod:crate");
        net.minecraft.nbt.ListTag inv = new net.minecraft.nbt.ListTag();
        net.minecraft.nbt.CompoundTag stackNoSlot = new net.minecraft.nbt.CompoundTag();
        stackNoSlot.putString("id", "minecraft:iron_ingot");
        stackNoSlot.putInt("count", 12);
        inv.add(stackNoSlot);
        modded.put("inventory", inv);
        Map<String, Integer> modOut = new LinkedHashMap<>();
        ContainerNeeds.countBlockEntity(modded, modOut);
        check("模组容器 inventory 里的东西也统计", modOut.getOrDefault("minecraft:iron_ingot", 0) == 12);

        // 数量为 1 时 count 会被省略，靠槽位列表也能认出来
        net.minecraft.nbt.ListTag single = new net.minecraft.nbt.ListTag();
        net.minecraft.nbt.CompoundTag onlyId = new net.minecraft.nbt.CompoundTag();
        onlyId.putString("id", "minecraft:torch");
        net.minecraft.nbt.CompoundTag singleEntry = new net.minecraft.nbt.CompoundTag();
        singleEntry.putInt("slot", 0);
        singleEntry.put("item", onlyId);
        single.add(singleEntry);
        net.minecraft.nbt.CompoundTag singleBe = new net.minecraft.nbt.CompoundTag();
        singleBe.putString("id", "minecraft:chest");
        singleBe.put("Items", single);
        Map<String, Integer> singleOut = new LinkedHashMap<>();
        ContainerNeeds.countBlockEntity(singleBe, singleOut);
        check("省略 count 的单个物品也算 1 个", singleOut.getOrDefault("minecraft:torch", 0) == 1);

        // 新版投影格式：方块实体根标签平铺（带 id / components），不能把方块本身当成物品
        net.minecraft.nbt.CompoundTag comparator = new net.minecraft.nbt.CompoundTag();
        comparator.putString("id", "minecraft:comparator");
        comparator.putInt("x", 81);
        comparator.putInt("OutputSignal", 0);
        comparator.put("components", new net.minecraft.nbt.CompoundTag());
        Map<String, Integer> comparatorOut = new LinkedHashMap<>();
        ContainerNeeds.countBlockEntity(comparator, comparatorOut);
        check("方块实体本身不会被当成物品", comparatorOut.isEmpty());

        // 新版 Items 结构：{Slot:0b, count:64, id:"..."}（物品就是条目本身）
        net.minecraft.nbt.ListTag flatItems = new net.minecraft.nbt.ListTag();
        net.minecraft.nbt.CompoundTag flatEntry = new net.minecraft.nbt.CompoundTag();
        flatEntry.putByte("Slot", (byte) 0);
        flatEntry.putInt("count", 64);
        flatEntry.putString("id", "minecraft:powered_rail");
        flatItems.add(flatEntry);
        net.minecraft.nbt.CompoundTag dropper = new net.minecraft.nbt.CompoundTag();
        dropper.putString("id", "minecraft:dropper");
        dropper.put("components", new net.minecraft.nbt.CompoundTag());
        dropper.put("Items", flatItems);
        Map<String, Integer> dropperOut = new LinkedHashMap<>();
        ContainerNeeds.countBlockEntity(dropper, dropperOut);
        check("新版平铺 Items 也能统计", dropperOut.getOrDefault("minecraft:powered_rail", 0) == 64);
        check("发射器本身没被算进去", !dropperOut.containsKey("minecraft:dropper"));

        // 潜影盒物品：components 里的 container 是列表（新版）
        net.minecraft.nbt.ListTag containerList = new net.minecraft.nbt.ListTag();
        net.minecraft.nbt.CompoundTag inner = new net.minecraft.nbt.CompoundTag();
        net.minecraft.nbt.CompoundTag innerItem = new net.minecraft.nbt.CompoundTag();
        innerItem.putString("id", "minecraft:carrot");
        innerItem.putInt("count", 64);
        inner.putInt("slot", 0);
        inner.put("item", innerItem);
        containerList.add(inner);
        net.minecraft.nbt.CompoundTag shulkerComps = new net.minecraft.nbt.CompoundTag();
        shulkerComps.put("minecraft:container", containerList);
        net.minecraft.nbt.CompoundTag shulkerItem = new net.minecraft.nbt.CompoundTag();
        shulkerItem.putString("id", "minecraft:shulker_box");
        shulkerItem.putInt("count", 1);
        shulkerItem.put("components", shulkerComps);
        Map<String, Integer> shulkerItemOut = new LinkedHashMap<>();
        ContainerNeeds.countStack(shulkerItem, shulkerItemOut, 0);
        check("潜影盒物品里的东西（列表写法）也统计",
                shulkerItemOut.getOrDefault("minecraft:carrot", 0) == 64);



        // 潜影盒里的东西：容器组件
        net.minecraft.nbt.CompoundTag shulker = new net.minecraft.nbt.CompoundTag();
        shulker.putString("id", "minecraft:shulker_box");
        net.minecraft.nbt.CompoundTag components = new net.minecraft.nbt.CompoundTag();
        net.minecraft.nbt.CompoundTag container = new net.minecraft.nbt.CompoundTag();
        net.minecraft.nbt.ListTag content = new net.minecraft.nbt.ListTag();
        content.add(itemEntry("minecraft:diamond_block", 5));
        container.put("content", content);
        components.put("minecraft:container", container);
        shulker.put("components", components);
        Map<String, Integer> shulkerOut = new LinkedHashMap<>();
        ContainerNeeds.countStack(shulker, shulkerOut, 0);
        int shulkerBody = 0;
        for (Map.Entry<String, Integer> entry : shulkerOut.entrySet()) {
            if (entry.getKey().startsWith("minecraft:shulker_box")) {
                shulkerBody += entry.getValue();
            }
        }
        check("潜影盒本体算 1 个", shulkerBody == 1);
        check("潜影盒里的东西也算", shulkerOut.getOrDefault("minecraft:diamond_block", 0) == 5);

        var nested = itemEntry("minecraft:stone", 5).getCompoundOrEmpty("item");
        var liveStack = new ItemStack(Items.STONE, 5);
        for (int layer = 1; layer <= 4; layer++) {
            liveStack = shulkerOf(liveStack);
            var slot = new net.minecraft.nbt.CompoundTag();
            slot.put("item", nested);
            slot.putInt("slot", 0);
            var contents = new net.minecraft.nbt.ListTag();
            contents.add(slot);
            var nestedComponents = new net.minecraft.nbt.CompoundTag();
            nestedComponents.put("minecraft:container", contents);
            nested = itemEntry("minecraft:shulker_box",1).getCompoundOrEmpty("item");
            nested.put("components",nestedComponents);
            var result = new HashMap<String,Integer>();
            ContainerNeeds.countStack(nested,result,0);
            var observed = new HashMap<String,Integer>();
            ContainerCounter.countContainer(new StubContainer(liveStack), observed, result.keySet(), result.keySet());
            check("嵌套投影与实物品种键及数量一致，第" + layer + "层", result.equals(observed));
            check("嵌套投影和仓库计数深度一致，第" + layer + "层",
                    result.getOrDefault("minecraft:stone",0) == (layer<=ContainerCounter.MAX_DEPTH ? 5 : 0));
        }

        // 老格式（没有 item 子标签、Count 大写）也要能读
        net.minecraft.nbt.CompoundTag legacy = new net.minecraft.nbt.CompoundTag();
        legacy.putString("id", "minecraft:redstone");
        legacy.putInt("Count", 32);
        net.minecraft.nbt.ListTag legacyItems = new net.minecraft.nbt.ListTag();
        legacyItems.add(legacy);
        Map<String, Integer> legacyOut = new LinkedHashMap<>();
        ContainerNeeds.countItems(legacyItems, legacyOut);
        check("老格式物品也能统计", legacyOut.getOrDefault("minecraft:redstone", 0) == 32);

        // 空 / 坏数据不崩
        Map<String, Integer> empty = new LinkedHashMap<>();
        ContainerNeeds.countBlockEntity(new net.minecraft.nbt.CompoundTag(), empty);
        check("没有 Items 的方块实体不产生材料", empty.isEmpty());
        ContainerNeeds.countBlockEntity(null, empty);
        ContainerNeeds.countItems(null, empty);
        ContainerNeeds.countStack(null, empty, 0);
        check("空数据不崩", empty.isEmpty());
    }

    private static net.minecraft.nbt.CompoundTag itemEntry(String id, int count) {
        net.minecraft.nbt.CompoundTag stack = new net.minecraft.nbt.CompoundTag();
        stack.putString("id", id);
        stack.putInt("count", count);
        net.minecraft.nbt.CompoundTag entry = new net.minecraft.nbt.CompoundTag();
        entry.putInt("slot", 0);
        entry.put("item", stack);
        return entry;
    }
    // ------------------------------------------------------------------
    // 忽略材料：不计入需求/缺口，HUD 不显示
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 两套收集模式：建筑材料 / 容器填充物，分开认领、分开算缺口
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 品种键：装了不同东西的潜影盒算不同需求
    // ------------------------------------------------------------------

    private static void checkItemSignature() {
        net.minecraft.world.item.ItemStack emptyBox =
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHULKER_BOX);
        check("空潜影盒没有品种后缀", !ItemSignature.hasVariant(ItemSignature.keyOf(emptyBox)));

        net.minecraft.world.item.ItemStack woodBox = emptyBox.copy();
        woodBox.set(net.minecraft.core.component.DataComponents.CONTAINER,
                net.minecraft.world.item.component.ItemContainerContents.fromItems(
                        List.of(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_LOG, 3))));
        net.minecraft.world.item.ItemStack stoneBox = emptyBox.copy();
        stoneBox.set(net.minecraft.core.component.DataComponents.CONTAINER,
                net.minecraft.world.item.component.ItemContainerContents.fromItems(
                        List.of(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, 3))));

        String woodKey = ItemSignature.keyOf(woodBox);
        String stoneKey = ItemSignature.keyOf(stoneBox);
        var totals = new java.util.HashMap<String, Integer>();
        var generic = "minecraft:shulker_box";
        ContainerCounter.countContainer(new StubContainer(emptyBox, woodBox, stoneBox),
                totals, java.util.Set.of(generic, woodKey), java.util.Set.of(generic, woodKey));
        check("空盒、木盒和石盒不重复抵扣", totals.getOrDefault(generic, 0) == 1
                && totals.getOrDefault(woodKey, 0) == 1);
        var splitBoard = new Board();
        splitBoard.rows.add(new Board.Row(generic,1,0,List.of(new Board.Claim("Alex",1))));
        splitBoard.fillRows.add(new Board.Row(woodKey,1,0,List.of(new Board.Claim("Steve",1))));
        var alex = new cn.materialstockpile.client.CarriedInventory(splitBoard,"Alex");
        var packedOnly = alex.count(new StubContainer(woodBox));
        check("别人认领的指定木盒不抵扣本人的普通盒", packedOnly.isEmpty()
                && !splitBoard.displayWithCarried("Alex",packedOnly).rows.getFirst().done());
        var oneEmpty = alex.count(new StubContainer(woodBox, emptyBox));
        check("另有空盒时建筑只计一个盒体", oneEmpty.equals(Map.of(generic,1)));
        var storedBoxes = new HashMap<String,Integer>();
        ContainerCounter.countContainer(new StubContainer(woodBox), storedBoxes, Set.of(generic, woodKey), Set.of(woodKey));
        check("转存后木盒仍只算指定填充", storedBoxes.equals(Map.of(woodKey,1)));
        var looseOnly = new ContainerCounter.Filter(Set.of("minecraft:stone"),Set.of(woodKey));
        check("只收散料时跳过无关盒体签名", !looseOnly.needsSignature(generic));
        var nestedItems = new HashMap<String,Integer>();
        ContainerCounter.countMatching(new StubContainer(woodBox,stoneBox),nestedItems,looseOnly);
        check("跳过签名仍统计盒内石头", nestedItems.equals(Map.of("minecraft:stone",3)));
        var inventoryBoard = new Board();
        inventoryBoard.fillRows.add(new Board.Row(generic,1,0,List.of(new Board.Claim("Alex",1))));
        inventoryBoard.fillRows.add(new Board.Row(woodKey,1,0,List.of(new Board.Claim("Alex",1))));
        inventoryBoard.fillRows.add(new Board.Row("minecraft:stone",4,0,List.of(new Board.Claim("Alex",4))));
        var tracker = new cn.materialstockpile.client.CarriedInventory(inventoryBoard,"Alex");
        var bag = tracker.count(new StubContainer(woodBox, stoneBox, new ItemStack(Items.STONE,1)));
        var shown = inventoryBoard.displayWithCarried("Alex", bag);
        check("背包区分空盒与指定内容盒并计入盒内散料", !bag.containsKey(generic)
                && shown.fillRows.get(1).done() && shown.fillRows.get(2).got()==4 && shown.fillTotalMissing()==1);
        check("背包新增空盒后填充收齐", inventoryBoard.displayWithCarried("Alex", tracker.count(
                new StubContainer(emptyBox, woodBox, stoneBox, new ItemStack(Items.STONE,1)))).allComplete());
        check("装了木头的潜影盒带品种后缀", ItemSignature.hasVariant(woodKey));
        check("木头的和石头的不是同一个键", !woodKey.equals(stoneKey));
        check("同内容同键", woodKey.equals(ItemSignature.keyOf(woodBox.copy())));
        check("品种键能取回基础物品", ItemIds.item(woodKey) != null);
        check("品种键的基础 id 正确", "minecraft:shulker_box".equals(ItemSignature.baseId(woodKey)));

        // NBT 那边的签名要和物品这边一致（否则客户端算的需求和服务端扫出来的对不上）
        net.minecraft.nbt.CompoundTag woodNbt = new net.minecraft.nbt.CompoundTag();
        woodNbt.putString("id", "minecraft:shulker_box");
        woodNbt.putInt("count", 1);
        net.minecraft.nbt.ListTag content = new net.minecraft.nbt.ListTag();
        net.minecraft.nbt.CompoundTag item = new net.minecraft.nbt.CompoundTag();
        item.putString("id", "minecraft:oak_log");
        item.putInt("count", 3);
        net.minecraft.nbt.CompoundTag entry = new net.minecraft.nbt.CompoundTag();
        entry.putInt("slot", 0);
        entry.put("item", item);
        content.add(entry);
        net.minecraft.nbt.CompoundTag components = new net.minecraft.nbt.CompoundTag();
        components.put("minecraft:container", content);
        woodNbt.put("components", components);
        Map<String, Integer> nbtKeys = new LinkedHashMap<>();
        ContainerNeeds.countBlockEntity(new net.minecraft.nbt.CompoundTag(), nbtKeys);
        Map<String, Integer> counted = new LinkedHashMap<>();
        net.minecraft.nbt.ListTag items = new net.minecraft.nbt.ListTag();
        items.add(woodNbt);
        ContainerNeeds.countItems(items, counted);
        check("NBT 统计也按品种键分开", counted.containsKey(woodKey));
    }

    private static void checkTwoLists() {
        TaskData task = new TaskData();
        task.id = "two-lists";
        task.required.put("minecraft:stone", 100);
        task.fillRequired.put("minecraft:carrot", 64);
        task.stored.put("minecraft:stone", 40);
        task.stored.put("minecraft:carrot", 0);

        check("两套需求各自独立", task.requiredTotal(TaskData.LIST_BLOCK) == 100
                && task.requiredTotal(TaskData.LIST_FILL) == 64);
        check("两套缺口各自独立", task.missingTotal(TaskData.LIST_BLOCK) == 60
                && task.missingTotal(TaskData.LIST_FILL) == 64);

        check("建筑材料的认领成功", task.setClaim(TaskData.LIST_BLOCK, "minecraft:stone", "Alice", 60) == null);
        check("填充物的认领成功", task.setClaim(TaskData.LIST_FILL, "minecraft:carrot", "Bob", 64) == null);
        check("两套认领互不影响", task.claimedTotal(TaskData.LIST_BLOCK, "minecraft:stone") == 60
                && task.claimedBy(TaskData.LIST_FILL, "minecraft:carrot", "Bob") == 64);
        check("填充物列表里认领不会串到建筑材料", task.claimedTotal(TaskData.LIST_BLOCK, "minecraft:carrot") == 0);
        check("建筑材料超额仍会拒绝",
                task.setClaim(TaskData.LIST_BLOCK, "minecraft:stone", "Bob", 100) != null);

        Board board = task.snapshot();
        check("快照里有填充物行", board.fillRows.size() == 1
                && "minecraft:carrot".equals(board.fillRows.get(0).id()));
        check("快照填充物带认领人",
                board.fillRows.get(0).claimTotal() == 64);
        check("建筑材料和填充物缺口分开", board.totalMissing() == 60 && board.fillTotalMissing() == 64);

        TaskData back = TaskData.fromJson(task.toJson());
        check("填充物需求能存档往返", back.fillRequired.getOrDefault("minecraft:carrot", 0) == 64);
        check("填充物认领能存档往返", back.claimedBy(TaskData.LIST_FILL, "minecraft:carrot", "Bob") == 64);

        task.setIgnored(TaskData.LIST_FILL, "minecraft:carrot", true);
        check("填充物忽略独立", TaskData.fromJson(task.toJson()).fillIgnored.contains("minecraft:carrot"));
        check("忽略填充物不影响建筑材料", !task.ignored.contains("minecraft:carrot"));

        String taskJson = ClientOps.task("two-lists", "测试", "",
                Map.of("minecraft:stone", 100), Map.of("minecraft:carrot", 64), 30000);
        check("任务报文里带 fill",
                taskJson.contains("\"fill\"") && taskJson.contains("minecraft:carrot"));
        check("认领报文带 list=fill",
                ClientOps.claimBatch("two-lists", ClientOps.LIST_FILL, Map.of("minecraft:carrot", 64))
                        .contains("\"list\":\"fill\""));

        String boardJson = board.toJson();
        Board parsedBoard = Board.fromJson(boardJson);
        check("看板报文带 fill 行", parsedBoard.fillRows.size() == 1);
    }

    private static void checkIgnore() {
        TaskData task = new TaskData();
        task.id = "ignore-test";
        task.required.put("minecraft:stone", 100);
        task.required.put("minecraft:dirt", 50);
        task.stored.put("minecraft:stone", 10);

        check("初始没有忽略项", task.requiredCount() == 2);
        check("可以忽略一项", task.setIgnored("minecraft:dirt", true));
        check("重复忽略不会重复生效", !task.setIgnored("minecraft:dirt", true));
        check("忽略后种类数减一", task.requiredCount() == 1);
        check("忽略后需求总数不算它", task.requiredTotal() == 100);
        check("忽略后缺口不算它", task.missingTotal() == 90);
        check("忽略不在需求里的材料无效", !task.setIgnored("minecraft:gold_ingot", true));
        check("忽略空 id 无效", !task.setIgnored("", true));

        Board board = task.snapshot();
        check("快照带上忽略标记", board.isIgnored("minecraft:dirt"));
        check("快照缺口跳过忽略项", board.totalMissing() == 90);
        check("快照需求跳过忽略项", board.totalNeed() == 100);
        check("可见行列表不含忽略项", board.visibleRows().size() == 1);

        TaskData back = TaskData.fromJson(task.toJson());
        check("忽略列表能存档往返", back.ignored.contains("minecraft:dirt"));

        check("可以取消忽略", task.setIgnored("minecraft:dirt", false));
        check("取消后重新计入", task.requiredCount() == 2);

        Board display = new Board();
        display.id = "display";
        display.rows.add(new Board.Row("minecraft:stone", 100, 0, List.of()));
        display.rows.add(new Board.Row("minecraft:dirt", 10, 0, List.of()));
        display.ignored.add("minecraft:stone");
        check("界面排序把忽略的排最后",
                "minecraft:dirt".equals(display.sortedForDisplay().get(0).id()));

        String json = ClientOps.ignore("ignore-test", List.of("minecraft:stone"), true);
        check("忽略报文带 op / on / items",
                json.contains("\"op\":\"ignore\"") && json.contains("\"on\":true")
                        && json.contains("minecraft:stone"));
    }

    private static void checkKindCounts() {
        var empty = new Board.KindCounts(0, 0, 0, 0);
        check("未选任务为零", new Board().kindCounts().equals(empty));
        StockpileState state = new StockpileState();
        TaskData task = state.ensureTask("kinds");
        String stone = "minecraft:stone";
        String wood = "minecraft:oak_log";
        String apple = "minecraft:apple";
        task.required.put(stone, 2);
        task.required.put(wood, 4);
        task.fillRequired.put(stone, 3);
        task.fillRequired.put(apple, 8);
        task.stored.put(wood, 7);
        task.stored.put(stone, 1);
        task.stored.put(apple, 3);
        task.setClaim(stone,"Alex",1);
        task.setClaim("fill",stone,"Alex",3);
        task.setClaim("fill",apple,"Alex",5);
        Board b = Board.fromJson(task.snapshot().toJson());
        var counts = b.kindCounts();
        check("建筑2种填充2种，共用1种，总3种缺2种", counts.equals(new Board.KindCounts(3, 2, 2, 2))
                && counts.shared() == 1 && task.totalRequiredKinds() == 3);
        check("任务目录也按品种去重", TaskList.fromJson(state.catalogue().toJson()).find(task.id).items() == 3);
        check("背包补足建筑后，填充不足仍缺同一品种",
                b.displayWithCarried("Alex", Map.of(stone, 1, apple, 4)).kindCounts().equals(counts));
        Board personal = b.displayWithCarried("Alex", Map.of(stone, 4, apple, 5));
        check("背包先补建筑再分给填充，同种材料只抵扣一次", personal.allComplete()
                && personal.kindCounts().missing() == 0 && personal.rows.getFirst().carried() == 1
                && personal.fillRows.getFirst().carried() == 3 && personal.fillRows.getFirst().stored() == 0);
        check("同种物品少一个仍缺一个", b.displayWithCarried("Alex", Map.of(stone, 3, apple, 5)).fillTotalMissing() == 1);
        check("背包不写回原始快照或导出库存", b.kindCounts().equals(counts)
                && Board.fromJson(personal.toJson()).kindCounts().equals(counts));
        task.stored.put(stone, 5);
        check("同种两页收齐才减掉一个缺少品种", task.snapshot().kindCounts().equals(new Board.KindCounts(3, 2, 2, 1)));
        task.stored.put(apple, 8);
        check("全部收齐仍显示总数", task.snapshot().kindCounts().equals(new Board.KindCounts(3, 2, 2, 0)));
        task.ignored.add(stone);
        check("只忽略建筑页的共用品种", task.snapshot().kindCounts().equals(new Board.KindCounts(3, 1, 2, 0))
                && task.totalRequiredKinds() == 3);
        task.fillIgnored.add(stone);
        check("两页都忽略才扣除", task.snapshot().kindCounts().equals(new Board.KindCounts(2, 1, 1, 0))
                && task.totalRequiredKinds() == 2);
        task.fillIgnored.add(apple);
        task.ignored.add(wood);
        check("全部忽略为零", task.snapshot().kindCounts().equals(empty) && task.totalRequiredKinds() == 0);
        Board variants = new Board();
        for (String id : List.of("minecraft:shulker_box", "minecraft:shulker_box#aaaa1111",
                "minecraft:shulker_box#bbbb2222", "minecraft:shulker_box#bbbb2222")) {
            variants.fillRows.add(new Board.Row(id, 1, 0, null));
        }
        check("空盒与不同内容盒分开，相同品种重复行去重",
                variants.kindCounts().equals(new Board.KindCounts(3, 0, 3, 3)));
        TaskData large = new TaskData();
        for (int i = 0; i < 6000; ++i) {
            large.required.put("id" + i, 1);
            large.fillRequired.put("id" + (i + 3000), 2);
        }
        check("大清单放大3倍不影响品种数量", large.setMultiplier(3) == null
                && large.snapshot().kindCounts().equals(new Board.KindCounts(9000, 6000, 6000, 9000))
                && large.totalRequiredKinds() == 9000);
    }

    private static void checkClaimedInventory() {
        String stone = "minecraft:stone";
        String apple = "minecraft:apple";
        var bag = Map.of(stone, 1043, apple, 202);
        var items = new StubContainer(new ItemStack(Items.STONE, 20), new ItemStack(Items.APPLE, 8));
        var task = new TaskData();
        task.importNeeds(Map.of(stone, 4), Map.of(stone, 8, apple, 4), 1);
        Board empty = task.snapshot();
        check("未认领时背包1043个仍为0/4", empty.displayWithCarried("Alex", bag).totalMissing() == 4
                && empty.displayWithCarried("Alex", bag).fillTotalMissing() == 12);
        var noClaim = new cn.materialstockpile.client.CarriedInventory(empty, "Alex");
        Container forbidden = (Container) java.lang.reflect.Proxy.newProxyInstance(Container.class.getClassLoader(),
                new Class<?>[]{Container.class}, (p, m, args) -> { throw new AssertionError("inventory read: " + m); });
        check("无人认领不读取任何背包槽位", noClaim.isEmpty() && noClaim.count(forbidden).isEmpty());
        task.setClaim(stone, "Steve", 4);
        task.setClaim("fill", apple, "Steve", 4);
        task.setClaim("fill", stone, "Steve", 3);
        task.setClaim("fill", stone, "Alex", 2);
        Board board = Board.fromJson(task.snapshot().toJson());
        var tracked = new cn.materialstockpile.client.CarriedInventory(board, "Alex");
        check("只跟踪本人负责的物品", tracked.count(items).equals(Map.of(stone,20)));
        check("旁观者不读取背包", new cn.materialstockpile.client.CarriedInventory(board, "Sam").count(forbidden).isEmpty());
        Board personal = board.displayWithCarried("Alex", bag);
        Board.Row own = personal.fillRows.stream().filter(r -> stone.equals(r.id())).findFirst().orElseThrow();
        check("同物品跨页只计本人认领的填充行", personal.totalMissing() == 4
                && personal.fillTotalMissing() == 10 && own.got() == 2 && own.missing() == 6 && !own.done());
        check("两人分领不重复扣除已计入的背包", own.unclaimedMissing() == 3
                && ClaimPlanner.allowedFor(own, "Alex") == 5
                && ClaimPlanner.planFillMissing(List.of(own), "Alex").get(stone) == 5);
        Board other = personal.displayWithCarried("Steve", Map.of(stone,6));
        check("切换身份后只按新玩家背包分配", other.totalMissing() == 0 && other.fillTotalMissing() == 10
                && other.rows.getFirst().carried() == 4 && !other.allComplete());
        check("旁观者或无身份不继承背包", personal.displayWithCarried("Sam", bag).fillTotalMissing() == 12
                && personal.displayWithCarried(null, bag).fillTotalMissing() == 12
                && personal.displayWithCarried("", bag).fillTotalMissing() == 12);
        check("取消本人认领成功", task.setClaim("fill",stone,"Alex",0) == null);
        Board cancelled = Board.fromJson(task.snapshot().toJson());
        check("取消认领后背包不变也回到仓库数量", cancelled.displayWithCarried("Alex",bag).fillTotalMissing() == 12
                && new cn.materialstockpile.client.CarriedInventory(cancelled, "Alex").count(forbidden).isEmpty());
        task.stored.put(stone, 3);
        Board deposited = task.snapshot();
        Board.Row claim = deposited.displayWithCarried("Steve",bag).rows.getFirst();
        check("缺口只有1时最多抵扣1个", claim.stored() == 3 && claim.carried() == 1 && claim.got() == 4);
        check("旁观者只看到仓库实际数量", deposited.displayWithCarried("Alex",bag).rows.getFirst().got() == 3);
        Board over = new Board();
        over.rows.add(new Board.Row(stone,4,1043,List.of(new Board.Claim("Alex",4))));
        var capped = over.displayWithCarried("Alex",bag).rows.getFirst();
        check("仓库超额列表显示4/4且保留真实库存", capped.progressCount() == 4 && capped.stored() == 1043
                && capped.carried() == 0 && new cn.materialstockpile.client.CarriedInventory(over,"Alex").isEmpty());
        over.rows.clear();
        over.rows.add(new Board.Row(stone,4,0,List.of(new Board.Claim("Alex",4))));
        over.ignored.add(stone);
        check("已忽略的认领不再检测", new cn.materialstockpile.client.CarriedInventory(over,"Alex").count(forbidden).isEmpty()
                && over.displayWithCarried("Alex",bag).totalStored() == 0 && over.displayWithCarried("Alex",bag).rows.getFirst().got()==0);
    }

    private static void checkFillProgress() {
        StockpileState state = new StockpileState();
        TaskData task = state.ensureTask("fill-progress");
        String a = "minecraft:stone";
        String b = "minecraft:apple";
        task.required.put(a, 4);
        task.stored.put(a, 4);
        task.fillRequired.put(b, 8);
        task.stored.put(b, 3);
        task.fillClaims.put(b, new java.util.LinkedHashMap<>(Map.of("Alex", 5)));
        Board board = Board.fromJson(task.snapshot().toJson());
        Board.Row row = board.sortedFillDisplay().getFirst();
        check("仓库3个并认领5个仍缺5个", row.got()==3 && !row.done() && row.missing()==5);
        var partial = board.displayWithCarried("Alex", Map.of(b, 4));
        check("仓库3背包4仍缺1且不打勾", partial.fillTotalMissing()==1 && !partial.fillRows.getFirst().done()
                && partial.fillProgress()==0.875 && partial.pendingFillByNeed().size()==1);
        var personal = board.displayWithCarried("Alex", Map.of(b, 5));
        var combined = personal.sortedFillDisplay().getFirst();
        check("仓库3背包5个人8/8打勾", combined.got()==8 && combined.done()
                && combined.stored()==3 && combined.carried()==5 && personal.fillProgress()==1
                && personal.pendingFillByNeed().isEmpty() && personal.allComplete());
        check("失去背包物品重新出现且不累加", board.displayWithCarried("Alex", Map.of(b, 2)).fillTotalMissing()==3
                && board.displayWithCarried("Alex", Map.of()).fillTotalMissing()==5);
        for (int stored = 0; stored <= 3; stored++) {
            Board moving = new Board();
            moving.fillRows.add(new Board.Row(b,12,stored,List.of(new Board.Claim("Alex",12))));
            Board transfer = moving.displayWithCarried("Alex", Map.of(b,3-stored));
            check("3 个物品在背包和仓库间分配，入库 " + stored + " 后仍缺 9", transfer.fillTotalMissing()==9
                    && !transfer.fillRows.getFirst().done());
        }
        Board fillOnly = new Board();
        fillOnly.fillRows.add(new Board.Row("minecraft:dragon_head",12,0,List.of(new Board.Claim("Alex",12))));
        fillOnly.fillRows.add(new Board.Row("minecraft:heavy_core",12,0,List.of(new Board.Claim("Alex",12))));
        fillOnly.fillRows.add(new Board.Row("minecraft:stone",11,0,List.of(new Board.Claim("Alex",11))));
        var view = fillOnly.displayWithCarried("Alex", Map.of("minecraft:dragon_head",11));
        check("未齐材料按需求和ID固定顺序", view.pendingFillByNeed().getFirst().id().equals("minecraft:dragon_head")
                && view.sortedFillDisplay().getFirst().id().equals("minecraft:dragon_head")
                && view.pendingFillByNeed().getFirst().missing()==1);
        var complete = fillOnly.displayWithCarried("Alex", Map.of("minecraft:dragon_head",12));
        check("填充收齐后从HUD移除且在详情末尾保留勾", complete.pendingFillByNeed().size()==2
                && complete.sortedFillDisplay().getLast().done());
        fillOnly.fillIgnored.add("minecraft:stone");
        check("已忽略的填充行不占用背包", fillOnly.displayWithCarried("Alex", Map.of("minecraft:stone",11))
                .sortedFillDisplay().getLast().carried()==0);
        check("建筑100%，填充37.5%", board.progress() == 1 && board.fillProgress() == 0.375
                && ItemIds.formatPercent(board.fillProgress()).equals("37.5%"));
        check("缺一个也不四舍五入为100%", ItemIds.formatPercent(0.99999).equals("99.9%"));
        TaskList.Summary summary = TaskList.fromJson(state.catalogue().toJson()).find(task.id);
        check("目录分开同步", summary.buildProgress() == 1 && summary.fillProgress() == 0.375);
        task.stored.put(b, 8);
        check("8/8 才打勾", task.snapshot().fillRows.getFirst().done() && task.snapshot().allComplete());
        task.stored.put(b, 7);
        check("取出一个取消勾", !task.snapshot().fillRows.getFirst().done());
        task.fillIgnored.add(b);
        check("填充忽略项排除", task.snapshot().fillTotalNeed() == 0 && task.snapshot().allComplete());
    }

    private static void checkScrollBar() {
        ScrollBar.Pages pages = new ScrollBar.Pages();
        pages.set(false, 42, 200);
        pages.set(true, ScrollBar.scrollForDrag(pages.get(true), 75, 200, 50, 900), 900);
        check("容器拖动不改变建筑列表", pages.get(false) == 42 && pages.get(true) == 450);
        check("内容缩短后夹紧", pages.set(true, pages.get(true), 50) == 50);
        pages.reset();
        check("切换任务两页复位", pages.get(false) == 0 && pages.get(true) == 0);
        check("内容不够长时不动", ScrollBar.scrollForDrag(0, 50, 200, 50, 0) == 0);
        check("向下拖到底就是最大偏移", ScrollBar.scrollForDrag(0, 200, 200, 50, 900) == 900);
        check("拖过头也夹在最大值", ScrollBar.scrollForDrag(800, 500, 200, 50, 900) == 900);
        check("向上拖到头就是 0", ScrollBar.scrollForDrag(100, -500, 200, 50, 900) == 0);
        check("拖一半轨道滚一半内容", ScrollBar.scrollForDrag(0, 75, 200, 50, 900) == 450);
        check("从中间开始按位移累加", ScrollBar.scrollForDrag(300, 25, 200, 50, 900) == 450);
        check("滑块等于轨道时不除零", ScrollBar.scrollForDrag(0, 10, 50, 50, 10) == 10);
    }
    // ------------------------------------------------------------------
    // 人跑远了：区块卸载时别把已统计的数字清零
    // ------------------------------------------------------------------

    private static void checkScanPause() {
        TaskData task = new TaskData();
        task.id = "pause";
        task.required.put("minecraft:stone", 10);
        task.setBox(new int[]{0, 0, 0, 3, 0, 3});
        task.hasBox = true;

        FakeWarehouse world = new FakeWarehouse();
        world.missingX = 0;
        task.stored.put("minecraft:stone", 7);
        task.scan.tick(world, task, 64, 8);
        check("区块缺失时不访问方块且保留库存", world.reads == 0 && task.stored.get("minecraft:stone") == 7);
        check("区块没加载时标记等待", task.scan.waitingForChunk);
        world.missingX = -1;
        task.scan.tick(world, task, 64, 8);
        check("区块恢复后空仓库按实际库存更新", task.stored.isEmpty() && !task.scan.waitingForChunk);
        BlockPos pos = new BlockPos(1,0,1);
        world.stone(pos, 5);
        task.scan.markChanged(pos);
        task.scan.tick(world, task, 64, 8);
        check("无关区块卸载不影响缓存", !task.scan.unload(5, 0) && task.scan.containerCount() == 1);
        world.missingX = 0;
        task.scan.unload(0, 0);
        task.scan.tick(world, task, 64, 8);
        check("卸载清除索引但保留上轮统计", task.stored.get("minecraft:stone") == 5 && task.scan.waitingForChunk);
        world.missingX = -1;
        world.stone(pos, 9);
        task.scan.tick(world, task, 64, 8);
        check("重载后重新构建完整索引", task.stored.get("minecraft:stone") == 9 && !task.scan.waitingForChunk);

        // 快照里带上「仓库没加载」标志
        TaskData snapTask = new TaskData();
        snapTask.id = "snap2";
        snapTask.required.put("minecraft:stone", 10);
        snapTask.setBox(new int[]{0, 0, 0, 1, 0, 1});
        snapTask.hasBox = true;
        Board loaded = snapTask.snapshot();
        check("默认认为仓库已加载", loaded.boxLoaded);
        snapTask.scan.waitingForChunk = true;
        check("等待区块时快照标记未加载", !snapTask.snapshot().boxLoaded);
        check("未加载标志会存档往返", !Board.fromJson(snapTask.snapshot().toJson()).boxLoaded);
    }

    // Shift+拖动框选：拖拽区域 -> 行号区间
    // ------------------------------------------------------------------

    private static void checkRowBand() {
        int listTop = 100;
        int rowHeight = 16;
        int count = 10;
        // 行内容从 listTop + 2 开始，每行 16px

        int[] partial = RowBand.range(100, 140, listTop, 0, rowHeight, count);
        check("框选 100~140 盖到第 0~2 行", partial[0] == 0 && partial[1] == 2);
        check("覆盖判断包含两端", RowBand.covers(partial, 0) && RowBand.covers(partial, 2));
        check("覆盖判断排除区间外", !RowBand.covers(partial, 3));

        int[] beyond = RowBand.range(90, 9999, listTop, 0, rowHeight, count);
        check("拖出面板下方会夹到最后一行", beyond[0] == 0 && beyond[1] == count - 1);

        int[] above = RowBand.range(40, 60, listTop, 0, rowHeight, count);
        check("拖在列表上方算空", above[0] == -1);

        int[] scrolled = RowBand.range(100, 116, listTop, 20, rowHeight, count);
        check("滚动后行号跟着偏移", scrolled[0] == 1 && scrolled[1] == 2);

        var first = RowBand.start(107, listTop, 0);
        int[] down = RowBand.range(first.screenY(listTop, 32), 107, listTop, 32, rowHeight, count);
        check("按住 Shift 向下滚两行仍保留第一行起点", down[0] == 0 && down[1] == 2);
        var last = RowBand.start(107, listTop, 144);
        int[] up = RowBand.range(last.screenY(listTop, 0), 107, listTop, 0, rowHeight, count);
        check("从末行反向滚回首行框选全部", up[0] == 0 && up[1] == count - 1);
        var middle = RowBand.start(107, listTop, 73);
        int[] shifted = RowBand.range(middle.screenY(111, 99), 122, 111, 99, rowHeight, count);
        check("半行偏移和面板顶边变化后起点不丢失", shifted[0] == 4 && shifted[1] == 6);

        for (String list : List.of("block", "fill")) {
            TaskData task = new TaskData();
            String stone = "minecraft:stone";
            task.importNeeds(Map.of(stone, 8), Map.of(stone, 8), 1);
            task.setClaim(list, stone, "Alex", 2);
            task.setClaim(list, stone, "Steve", 6);
            task.setIgnored(list, stone, true);
            Board board = task.snapshot();
            var rows = "fill".equals(list) ? board.sortedFillDisplay() : board.sortedForDisplay();
            var release = ClaimPlanner.planRelease(rows, "Alex");
            check(list + " 模式忽略后可单独撤销本人认领", release.equals(Map.of(stone, 0))
                    && task.setClaim(list, stone, "Alex", release.get(stone)) == null);
            task.setIgnored(list, stone, false);
            Board restored = task.snapshot();
            var row = ("fill".equals(list) ? restored.fillRows : restored.rows).getFirst();
            check(list + " 恢复后仅保留他人认领", row.claimBy("Alex") == 0
                    && row.claimBy("Steve") == 6 && row.unclaimedMissing() == 2);
        }

        int[] reversed = RowBand.range(140, 100, listTop, 0, rowHeight, count);
        check("从下往上拖结果一致", reversed[0] == partial[0] && reversed[1] == partial[1]);

        check("空列表算空", RowBand.range(100, 200, listTop, 0, rowHeight, 0)[0] == -1);
        check("行高非法算空", RowBand.range(100, 200, listTop, 0, 0, 5)[0] == -1);
        check("空区间 covers 为假", !RowBand.covers(new int[]{-1, -1}, 0));
        check("null 区间 covers 为假", !RowBand.covers(null, 0));
    }

    // ------------------------------------------------------------------
    // Servux 读箱子：核对 Litematica 里我们用到的那几个 API 还在
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 本地模式：存档 -> 文件名
    // ------------------------------------------------------------------

    private static void checkWorldKey() {
        check("中文存档名会被替换成安全字符", WorldKey.sanitize("我的世界").equals("____"));
        check("普通服务器地址保持不变", WorldKey.sanitize("mc.acmax.icu").equals("mc.acmax.icu"));
        check("null 用兜底名", WorldKey.sanitize(null).equals("world"));
        check("空白用兜底名", WorldKey.sanitize("   ").equals("world"));

        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 80; i++) {
            longName.append('a');
        }
        String shortKey = WorldKey.sanitize(longName.toString());
        check("超长名字会被截断并补哈希", shortKey.length() > WorldKey.MAX_LENGTH
                && shortKey.startsWith("a".repeat(WorldKey.MAX_LENGTH))
                && shortKey.charAt(WorldKey.MAX_LENGTH) == '-');

        check("单机用存档名", WorldKey.describe("我的存档", null).equals("sp:我的存档"));
        check("联机用服务器地址", WorldKey.describe(null, "MC.AcMax.icu").equals("mp:mc.acmax.icu"));
        check("都没有时兜底", WorldKey.describe("", "  ").equals("world"));
        check("单机优先于服务器地址", WorldKey.describe("存档A", "1.2.3.4:25565").equals("sp:存档A"));
    }
    // ------------------------------------------------------------------
    // 配置面板（MaLiLib 的 GuiConfigsBase）
    // ------------------------------------------------------------------

    private static final String[] CONFIG_HOTKEYS = {"openKey", "openConfigs", "regionKey", "highlightKey"};

    private static final String[] CONFIG_HUD_OPTIONS = {
            "hudEnabled", "countCarried", "countContainerContents", "hudOnlyMyClaims", "hudClaimsFirst",
            "hudShowIcons", "hudShowBar",
            "hudRows", "hudScale", "hudAnchor", "hudMarginX", "hudMarginY", "collectCurrentPage", "collectOnlyMyClaims", "completionNotice"};

    private static void checkConfigPanel() {
        // 1) 语言键：面板每一项都要有名字和说明，否则界面会显示成原始 key
        try (InputStream in = VerifyMod.class.getClassLoader()
                .getResourceAsStream("assets/material_stockpile/lang/zh_cn.json")) {
            check("中文语言文件已打包", in != null);
            if (in != null) {
                var lang = com.google.gson.JsonParser
                        .parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                int missing = 0;
                check("不再显示固定增量按钮", !lang.has("material_stockpile.gui.claim_100")
                        && !lang.has("material_stockpile.gui.claim_1000"));
                for (String name : CONFIG_HOTKEYS) {
                    if (!lang.has("material_stockpile.config.hotkeys.name." + name)) {
                        missing++;
                    }
                    if (!lang.has("material_stockpile.config.hotkeys.comment." + name)) {
                        missing++;
                    }
                }
                for (String name : CONFIG_HUD_OPTIONS) {
                    if (!lang.has("material_stockpile.config.hud.name." + name)) {
                        missing++;
                    }
                    if (!lang.has("material_stockpile.config.hud.comment." + name)) {
                        missing++;
                    }
                }
                check("配置项的名字和说明都有翻译", missing == 0);
                check("面板标题与分组有翻译",
                        lang.has("material_stockpile.gui.configs.title")
                                && lang.has("material_stockpile.gui.configs")
                                && lang.has("material_stockpile.gui.configs.section.hotkeys")
                                && lang.has("material_stockpile.gui.configs.section.hud"));
            }
        } catch (Throwable t) {
            check("语言键检查未抛异常", false);
            print("        " + t);
        }

        // 2) 面板类本身（只加载不初始化）
        try {
            Class<?> multiplier = Class.forName("cn.materialstockpile.client.MultiplierScreen", false,
                    VerifyMod.class.getClassLoader());
            check("倍数窗口继承 MaLiLib 的 GuiTextInputBase",
                    fi.dy.masa.malilib.gui.GuiTextInputBase.class.isAssignableFrom(multiplier));
            check("倍数窗口绑定备货板和任务快照", multiplier.getConstructor(
                    cn.materialstockpile.client.StockpileScreen.class, Board.class) != null);
            Class<?> gui = Class.forName("cn.materialstockpile.client.GuiStockpileConfigs", false,
                    VerifyMod.class.getClassLoader());
            check("配置面板继承 MaLiLib 的 GuiConfigsBase",
                    fi.dy.masa.malilib.gui.GuiConfigsBase.class.isAssignableFrom(gui));
            check("面板构造器接收父界面",
                    gui.getConstructor(net.minecraft.client.gui.screens.Screen.class) != null);
        } catch (Throwable t) {
            check("配置面板类检查未抛异常", false);
            print("        " + t);
        }

        // 3) 配置项对象：ConfigBase 的静态初始化要 FabricLoader 环境，离线跑不了
        try {
            Class<?> configs = Class.forName("cn.materialstockpile.client.StockpileConfigs", true,
                    VerifyMod.class.getClassLoader());
            check("快捷键配置项存在", configs.getField("OPEN_KEY") != null
                    && configs.getField("REGION_KEY") != null && configs.getField("HIGHLIGHT_KEY") != null);
            Object hudOptions = configs.getField("HUD_OPTIONS").get(null);
            check("HUD 配置项数量 = " + CONFIG_HUD_OPTIONS.length,
                    hudOptions instanceof java.util.List<?> list && list.size() == CONFIG_HUD_OPTIONS.length);
        } catch (Throwable t) {
            print("[SKIP] 配置项对象需要 MaLiLib 运行时环境（离线没有 FabricLoader）："
                    + t.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------
    // Mixin 注入点（Mixin 的注解是 CLASS retention，只能读字节码）
    // ------------------------------------------------------------------

    private static void checkMixinWiring() {
        try {
            checkMixin("cn/materialstockpile/mixin/MixinGuiMainMenuLayout.class",
                    "fi.dy.masa.malilib.gui.GuiBase",
                    Map.of("initGui", "HEAD", "extractRenderState", "HEAD"));
            checkMixin("cn/materialstockpile/mixin/MixinGuiPlacementConfiguration.class",
                    "fi.dy.masa.litematica.gui.GuiPlacementConfiguration",
                    Map.of("initGui", "RETURN"));

            // 两个目标类上的关键成员，确认我们注入/调用的东西这一版还在
            Class<?> guiBase = Class.forName("fi.dy.masa.malilib.gui.GuiBase", false,
                    VerifyMod.class.getClassLoader());
            check("GuiBase 有 initGui()", guiBase.getDeclaredMethod("initGui") != null);
            boolean modern = SharedConstants.getCurrentVersion().id().startsWith("26.4");
            Class<?> graphics = Class.forName("net.minecraft.client.gui.GuiGraphicsExtractor");
            Class<?>[] renderArgs = modern ? new Class<?>[]{graphics}
                    : new Class<?>[]{graphics, int.class, int.class, float.class};
            check("GuiBase 的菜单渲染方法与当前版本匹配",
                    guiBase.getDeclaredMethod("extractRenderState", renderArgs) != null);
            Class<?>[] hudArgs = modern ? new Class<?>[]{graphics}
                    : new Class<?>[]{graphics, net.minecraft.client.DeltaTracker.class};
            check("HUD 实现了当前 Fabric 版本的绘制回调",
                    !java.lang.reflect.Modifier.isAbstract(cn.materialstockpile.client.StockpileHud.class
                            .getMethod("extractRenderState", hudArgs).getModifiers()));
            Class<?> action = Class.forName("fi.dy.masa.malilib.gui.button."
                    + (modern ? "IButtonActionHandler" : "IButtonActionListener"), false,
                    VerifyMod.class.getClassLoader());
            Class<?> context = fi.dy.masa.malilib.render.GuiContext.class;
            Class<?>[] drawArgs = modern ? new Class<?>[]{context}
                    : new Class<?>[]{context, int.class, int.class, float.class};
            for (Class<?> screen : List.of(cn.materialstockpile.client.StockpileScreen.class,
                    cn.materialstockpile.client.StockpileFileBrowserScreen.class,
                    cn.materialstockpile.client.MultiplierScreen.class)) {
                check(screen.getSimpleName() + " 使用对应版本的绘制方法",
                        screen.getSuperclass().getDeclaredMethod("drawContents", drawArgs) != null);
            }
            String field = modern ? "widgets" : "buttons";
            java.lang.reflect.Field buttons = guiBase.getDeclaredField(field);
            check("GuiBase." + field + " 包含菜单按钮",
                    java.lang.reflect.Modifier.isFinal(buttons.getModifiers())
                            && java.util.List.class.isAssignableFrom(buttons.getType())
                            && buttons.getGenericType().getTypeName().contains(modern ? "WidgetBase" : "ButtonBase"));
            check("主菜单访问器指向正确的按钮列表", field.equals(cn.materialstockpile.client.GuiCompat.BUTTON_LIST));
            check("按钮动作回调的返回值与当前 MaLiLib 匹配",
                    java.util.Arrays.stream(action.getDeclaredMethods()).anyMatch(method ->
                            java.lang.reflect.Modifier.isAbstract(method.getModifiers())
                            && method.getParameterCount() == 2
                            && method.getReturnType() == (modern ? boolean.class : void.class)));
            check("GuiBase 提供 addButton",
                    guiBase.getMethod("addButton",
                            fi.dy.masa.malilib.gui.button.ButtonBase.class,
                            action) != null);
            check("GuiBase 提供 getScreenWidth", guiBase.getMethod("getScreenWidth") != null);

            check("GuiBase 提供 getScreenHeight", guiBase.getMethod("getScreenHeight") != null);
            for (String method : List.of("getX", "getY", "getWidth", "getHeight")) {
                check("ButtonBase 支持 " + method,
                        fi.dy.masa.malilib.gui.button.ButtonBase.class.getMethod(method).getReturnType() == int.class);
            }

            Class<?> mainMenu = Class.forName("fi.dy.masa.litematica.gui.GuiMainMenu", false,
                    VerifyMod.class.getClassLoader());
            check("GuiMainMenu 有 initGui()", mainMenu.getDeclaredMethod("initGui") != null);

            Class<?> placementConfig = Class.forName("fi.dy.masa.litematica.gui.GuiPlacementConfiguration", false,
                    VerifyMod.class.getClassLoader());
            check("GuiPlacementConfiguration 有 initGui()",
                    placementConfig.getDeclaredMethod("initGui") != null);
            check("placement 字段仍公开且是 SchematicPlacement",
                    "fi.dy.masa.litematica.schematic.placement.SchematicPlacement"
                            .equals(placementConfig.getField("placement").getType().getName()));
            check("SchematicPlacement 有 getHashId()",
                    fi.dy.masa.litematica.schematic.placement.SchematicPlacement.class
                            .getMethod("getHashId").getReturnType() == java.util.UUID.class);

            check("mixin 插件类可加载",
                    Class.forName("cn.materialstockpile.mixin.StockpileMixinPlugin", false,
                            VerifyMod.class.getClassLoader()) != null);

            try (InputStream in = VerifyMod.class.getClassLoader()
                    .getResourceAsStream("material_stockpile.litematica.mixins.json")) {
                check("mixin 配置已打进包里", in != null);
                if (in != null) {
                    com.google.gson.JsonObject config = com.google.gson.JsonParser
                            .parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                    check("mixin 包名正确", "cn.materialstockpile.mixin".equals(config.get("package").getAsString()));
                    check("mixin 插件已登记",
                            "cn.materialstockpile.mixin.StockpileMixinPlugin".equals(config.get("plugin").getAsString()));
                    String clientMixins = config.getAsJsonArray("client").toString();
                    check("主菜单布局 mixin 挂在 client 列表", clientMixins.contains("MixinGuiMainMenuLayout"));
                    check("投影配置菜单 mixin 挂在 client 列表",
                            clientMixins.contains("MixinGuiPlacementConfiguration"));
                    check("mixin 失败时不硬崩（required=false）", !config.get("required").getAsBoolean());
                }
            }
        } catch (Throwable t) {
            check("Mixin 连线检查未抛异常", false);
            print("        " + t);
        }
    }

    /** 读一个 mixin 类的字节码，核对 @Mixin 目标和每个 @Inject 的 (方法, 注入点)。 */
    private static void checkMixin(String resource, String expectedTarget, Map<String, String> expectedInjections) {
        byte[] bytes;
        try (InputStream in = VerifyMod.class.getClassLoader().getResourceAsStream(resource)) {
            check(resource + " 已打进包里", in != null);
            if (in == null) {
                return;
            }
            bytes = in.readAllBytes();
        } catch (Throwable t) {
            check(resource + " 读取失败", false);
            return;
        }

        String[] target = new String[1];
        Map<String, String> found = new HashMap<>();
        new org.objectweb.asm.ClassReader(bytes).accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
            @Override
            public org.objectweb.asm.AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                if (!"Lorg/spongepowered/asm/mixin/Mixin;".equals(descriptor)) {
                    return null;
                }
                return new org.objectweb.asm.AnnotationVisitor(org.objectweb.asm.Opcodes.ASM9) {
                    @Override
                    public org.objectweb.asm.AnnotationVisitor visitArray(String name) {
                        return new org.objectweb.asm.AnnotationVisitor(org.objectweb.asm.Opcodes.ASM9) {
                            @Override
                            public void visit(String memberName, Object value) {
                                if (value instanceof org.objectweb.asm.Type type) {
                                    target[0] = type.getClassName();
                                } else if (value instanceof String text) {
                                    target[0] = text;
                                }
                            }
                        };
                    }
                };
            }

            @Override
            public org.objectweb.asm.MethodVisitor visitMethod(int access, String name, String descriptor,
                                                               String signature, String[] exceptions) {
                return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                    @Override
                    public org.objectweb.asm.AnnotationVisitor visitAnnotation(String d, boolean visible) {
                        if (!"Lorg/spongepowered/asm/mixin/injection/Inject;".equals(d)) {
                            return null;
                        }
                        String[] method = new String[1];
                        String[] at = new String[1];
                        return new org.objectweb.asm.AnnotationVisitor(org.objectweb.asm.Opcodes.ASM9) {
                            @Override
                            public org.objectweb.asm.AnnotationVisitor visitArray(String aname) {
                                if ("method".equals(aname)) {
                                    return new org.objectweb.asm.AnnotationVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                        @Override
                                        public void visit(String ignored, Object value) {
                                            method[0] = String.valueOf(value);
                                        }
                                    };
                                }
                                if ("at".equals(aname)) {
                                    return new org.objectweb.asm.AnnotationVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                        @Override
                                        public org.objectweb.asm.AnnotationVisitor visitAnnotation(String n, String dd) {
                                            return new org.objectweb.asm.AnnotationVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                                @Override
                                                public void visit(String key, Object value) {
                                                    if ("value".equals(key)) {
                                                        at[0] = String.valueOf(value);
                                                    }
                                                }
                                            };
                                        }
                                    };
                                }
                                return null;
                            }

                            @Override
                            public void visitEnd() {
                                if (method[0] != null) {
                                    found.put(method[0], at[0]);
                                }
                            }
                        };
                    }
                };
            }
        }, 0);

        check(resource + " 的 @Mixin 指向 " + expectedTarget, expectedTarget.equals(target[0]));
        for (Map.Entry<String, String> entry : expectedInjections.entrySet()) {
            check(resource + " 注入 " + entry.getKey() + " @" + entry.getValue(),
                    entry.getValue().equals(found.get(entry.getKey())));
        }
    }

    // ------------------------------------------------------------------
    // 报文编解码
    // ------------------------------------------------------------------

    private static void checkCodec() {
        Map<String, Integer> needs = new LinkedHashMap<>();
        needs.put("minecraft:stone", 12000);
        needs.put("minecraft:glass", 64);
        String taskJson = ClientOps.task("task-1", "塔", "塔.litematic", needs);

        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        Payloads.C2S_CODEC.encode(buffer, new Payloads.ClientMessage(taskJson));
        Payloads.ClientMessage decoded = Payloads.C2S_CODEC.decode(buffer);
        check("上行报文 编码/解码 一致", taskJson.equals(decoded.json()));

        Board board = new Board();
        board.id = "task-1";
        board.name = "塔";
        board.rows.add(new Board.Row("minecraft:stone", 12000, 3000,
                List.of(new Board.Claim("Steve", 2000))));
        String boardJson = board.toJson();
        FriendlyByteBuf buffer2 = new FriendlyByteBuf(Unpooled.buffer());
        Payloads.S2C_CODEC.encode(buffer2, new Payloads.BoardMessage(boardJson));
        Payloads.BoardMessage decodedBoard = Payloads.S2C_CODEC.decode(buffer2);
        check("下行报文 编码/解码 一致", boardJson.equals(decodedBoard.json()));

        String catalogueJson = new StockpileState().catalogue().toJson();
        check("空任务目录也能编成报文", catalogueJson.contains("\"kind\":\"tasks\""));

        check("超大上行先拦截，不截断 JSON", !Payloads.fitsRequest("x".repeat(32001), 32000));
        check("中文按实际 UTF-8 字节预算", !Payloads.fitsRequest("塔".repeat(12000), 32000));
        Map<String, Integer> many = new LinkedHashMap<>();
        for (int i = 0; i < 6000; i++) {
            String id = "minecraft:shulker_box#" + String.format(java.util.Locale.ROOT, "%08x", i);
            many.put(id, i + 1);
        }
        String request = ClientOps.task("large", "仓库测试", "塔.litematic", many, many, MessageParts.REQUEST_BYTES);
        String restored = transfer(request, true);
        var parsed = com.google.gson.JsonParser.parseString(restored).getAsJsonObject();
        check("6000 种建筑材料和 6000 种填充物完整发送", request.length() > Payloads.MAX_JSON
                && request.equals(restored) && parsed.getAsJsonArray("items").size() == 6000
                && parsed.getAsJsonArray("fill").size() == 6000);
        Map<String, Integer> serverItems = new HashMap<>();
        try {
            var parser = cn.materialstockpile.server.StockpileServer.class.getDeclaredMethod("parseNeeds",
                    com.google.gson.JsonArray.class, Map.class, Set.class);
            parser.setAccessible(true);
            parser.invoke(null, parsed.getAsJsonArray("items"), serverItems, new HashSet<String>());
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        check("服务端解析不在第 512 项停止", serverItems.equals(many));
        TaskData big = new TaskData();
        check("大清单可建立任务并调整倍数", big.importNeeds(serverItems, serverItems, 1) == null
                && big.setMultiplier(3) == null && big.required.size() == 6000);
        String tail = "minecraft:shulker_box#0000176f";
        TaskData saved = TaskData.fromJson(com.google.gson.JsonParser.parseString(big.toJson().toString()).getAsJsonObject());
        check("大清单存档重载保留倍数和两页末项", saved.multiplier() == 3 && saved.required.get(tail) == 18000
                && saved.fillRequired.get(tail) == 18000 && saved.required.equals(big.required));
        String json = saved.snapshot().toJson();
        String down = transfer(json, false);
        Board back = Board.fromJson(down);
        check("超出原下行包大小的看板也完整往返", json.length() > Payloads.MAX_BOARD_JSON
                && json.equals(down) && back.rows.size() == 6000 && back.fillRows.size() == 6000);
        String utf = "a".repeat(MessageParts.PART_BYTES - 1) + "塔📦";
        check("跨分包的中文和四字节字符无损", utf.equals(transfer(utf, true)));
        List<MessageParts.Part> parts = new ArrayList<>();
        MessageParts.send(request, MessageParts.REQUEST_BYTES, parts::add);
        var rx = new MessageParts.Receiver(MessageParts.REQUEST_BYTES);
        check("首包不能提前提交", rx.accept(parts.getFirst(), 1) == null && rx.pending());
        boolean refused = false;
        try { rx.accept(parts.get(2), 2); } catch (IllegalArgumentException expected) { refused = true; }
        check("丢包或乱序不提交残缺任务", refused && !rx.pending());
        rx.accept(parts.getFirst(), 3);
        check("中断的传输到期释放", rx.expired(31_000_000_000L));
        refused = false;
        try { rx.accept(parts.get(1), 31_000_000_000L); } catch (IllegalArgumentException expected) { refused = true; }
        check("过期后拒绝孤立续包", refused && !rx.pending());
        check("超出内存保护预算时不发送任何半包", !MessageParts.send(request, 512, part -> {
            throw new AssertionError("已发出部分数据");
        }));
        var limited = new MessageParts.Receiver(100);
        refused = false;
        try { limited.accept(parts.getFirst(), 1); } catch (IllegalArgumentException expected) { refused = true; }
        check("接收端先检查声明长度", refused && !limited.pending());
        var ids = new LinkedHashMap<String,Integer>();
        for (Item item : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
            if (item != Items.AIR) ids.put(ItemIds.of(item), 1);
            if (ids.size() == 513) break;
        }
        String boundary = ClientOps.task("small", "塔", "", ids);
        check("513 种不同注册物品可提交", ids.size() == 513 && com.google.gson.JsonParser.parseString(boundary)
                .getAsJsonObject().getAsJsonArray("items").size() == 513);
    }

    private static String transfer(String json, boolean up) {
        return transfer(json, up, false);
    }

    private static String transfer(String json, boolean up, boolean batch) {
        int limit = up ? MessageParts.REQUEST_BYTES : MessageParts.BOARD_BYTES;
        var rx = new MessageParts.Receiver(limit);
        List<String> messages = new ArrayList<>();
        boolean sent = MessageParts.send(json, limit, part -> {
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                MessageParts.Part decoded;
                if (batch) {
                    Payloads.LIST_PART_CODEC.encode(buf, new Payloads.ListPart(part));
                    if (buf.readableBytes() > 32000) throw new AssertionError("批量分包超长");
                    decoded = Payloads.LIST_PART_CODEC.decode(buf).part();
                } else if (up) {
                    Payloads.TASK_PART_CODEC.encode(buf, new Payloads.TaskPart(part));
                    if (buf.readableBytes() > 32000) throw new AssertionError("分包超长");
                    decoded = Payloads.TASK_PART_CODEC.decode(buf).part();
                } else {
                    Payloads.BOARD_PART_CODEC.encode(buf, new Payloads.BoardPart(part));
                    decoded = Payloads.BOARD_PART_CODEC.decode(buf).part();
                }
                String result = rx.accept(decoded, System.nanoTime());
                if (result != null) messages.add(result);
            } finally { buf.release(); }
        });
        if (!sent || messages.size() != 1 || rx.pending()) throw new AssertionError("组包失败");
        return messages.getFirst();
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static ItemStack shulkerOf(ItemStack... contents) {
        ItemStack box = new ItemStack(Items.SHULKER_BOX);
        box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(new ArrayList<>(List.of(contents))));
        return box;
    }

    private static ItemStack bundleOf(ItemStack... contents) {
        List<ItemStackTemplate> templates = new ArrayList<>();
        for (ItemStack stack : contents) {
            templates.add(ItemStackTemplate.fromNonEmptyStack(stack));
        }
        ItemStack bundle = new ItemStack(Items.BUNDLE);
        bundle.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(templates));
        return bundle;
    }

    private static final class StubContainer implements Container {
        private final NonNullList<ItemStack> items;

        private StubContainer(ItemStack... stacks) {
            this.items = NonNullList.withSize(Math.max(1, stacks.length), ItemStack.EMPTY);
            for (int i = 0; i < stacks.length; i++) {
                this.items.set(i, stacks[i]);
            }
        }

        @Override
        public int getContainerSize() {
            return this.items.size();
        }

        @Override
        public boolean isEmpty() {
            for (ItemStack stack : this.items) {
                if (!stack.isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public ItemStack getItem(int slot) {
            return this.items.get(slot);
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            ItemStack stack = this.items.get(slot);
            if (stack.isEmpty()) {
                return ItemStack.EMPTY;
            }
            ItemStack taken = stack.split(amount);
            this.items.set(slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
            return taken;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            ItemStack stack = this.items.get(slot);
            this.items.set(slot, ItemStack.EMPTY);
            return stack;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            this.items.set(slot, stack);
        }

        @Override
        public void setChanged() {
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }

        @Override
        public void clearContent() {
            this.items.clear();
        }
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            print("[PASS] " + name);
        } else {
            failed++;
            print("[FAIL] " + name);
        }
    }

    private static void print(String line) {
        OUT.println(line);
    }
}
