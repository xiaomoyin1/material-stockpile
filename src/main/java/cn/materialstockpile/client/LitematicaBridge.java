package cn.materialstockpile.client;

import cn.materialstockpile.net.ClientOps;
import cn.materialstockpile.net.Payloads;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.materials.MaterialListBase;
import fi.dy.masa.litematica.materials.MaterialListEntry;
import fi.dy.masa.litematica.materials.MaterialListUtils;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.selection.AreaSelection;
import fi.dy.masa.litematica.selection.Box;
import fi.dy.masa.litematica.selection.SelectionManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;

/**
 * 与 Litematica 的唯一接触面。
 *
 * <p>所有 Litematica / MaLiLib 的类都只在这个类里出现，并且调用前先确认模组在不在，
 * 这样服务端（没有这些模组）加载本模组时不会因为 NoClassDefFoundError 炸掉。
 */
public final class LitematicaBridge {
    private LitematicaBridge() {
    }

    public static boolean available() {
        return ModPresence.litematica();
    }

    /** 带错误信息的结果。 */
    public record Outcome(String json, String message, String taskId) {
        static Outcome ok(String json, String taskId) {
            return new Outcome(json, null, taskId);
        }

        static Outcome error(String message) {
            return new Outcome(null, message, "");
        }

        public boolean failed() {
            return this.json == null;
        }
    }

    /**
     * 用「当前投影」建任务。
     *
     * <p>优先用 Litematica 当前打开的材料列表（和玩家在界面里看到的一模一样），
     * 没有的话退回到「当前选中的投影」自带的材料列表。
     */
    public static Outcome buildTask() {
        if (!available()) {
            return Outcome.error("没装 Litematica / MaLiLib，没法从投影里取材料。");
        }
        try {
            SchematicPlacement placement = DataManager.getSchematicPlacementManager().getSelectedSchematicPlacement();
            MaterialListBase list = placement == null ? DataManager.getMaterialList() : placement.getMaterialList();
            if (list == null) {
                return Outcome.error("没有可用的投影：先在 Litematica 里选中一个投影，或打开一次它的材料列表。");
            }
            return taskFrom(list, placement);
        } catch (Throwable t) {
            return Outcome.error("取投影材料时出错：" + t);
        }
    }

    /** 用指定的投影放置建任务（从投影配置菜单点进来时用这个，指向的就是那一份投影）。 */
    public static Outcome buildTaskFor(SchematicPlacement placement) {
        if (!available()) {
            return Outcome.error("没装 Litematica / MaLiLib，没法从投影里取材料。");
        }
        if (placement == null) {
            return Outcome.error("拿不到这次打开的投影。");
        }
        try {
            return taskFrom(placement.getMaterialList(), placement);
        } catch (Throwable t) {
            return Outcome.error("取投影材料时出错：" + t);
        }
    }

    /**
     * 从磁盘上的原理图文件建任务——**不需要把投影加载进世界**。
     *
     * <p>走的是 Litematica 自己的读取流程（{@code createFromFile} + 材料列表工具），
     * 所以材料和放进去之后看到的完全一致；算完就把内存里的原理图丢掉。
     *
     * @param directory 文件所在目录（浏览器给的是「目录 + 文件名」两段）
     * @param fileName  文件名，含扩展名
     */
    public static Outcome buildTaskFromFile(java.nio.file.Path directory, String fileName) {
        if (!available()) {
            return Outcome.error("没装 Litematica / MaLiLib，没法读投影文件。");
        }
        if (directory == null || fileName == null || fileName.isBlank()) {
            return Outcome.error("没有选中文件。");
        }
        try {
            LitematicaSchematic schematic = LitematicaSchematic.createFromFile(directory, fileName);
            if (schematic == null) {
                return Outcome.error("读不了这个文件：" + fileName);
            }

            List<MaterialListEntry> entries = MaterialListUtils.createMaterialListFor(schematic);
            Map<String, Integer> needs = needsFromEntries(entries, 1);
            // 容器填充物单独一份：和建筑材料分开认领、分开算缺口（顺便留样本 NBT 给图标）
            Map<String, net.minecraft.nbt.CompoundTag> fillSamples = new java.util.LinkedHashMap<>();
            Map<String, Integer> fillNeeds = new java.util.LinkedHashMap<>();
            if (ClientConfig.get().countContainerContents) {
                collectContainerContents(schematic, schematic.getAreas().keySet(),
                        directory.resolve(fileName), fillNeeds, fillSamples);
            }
            if (needs.isEmpty()) {
                return Outcome.error("这个投影里没有方块（或者只有空气）。");
            }
            String relative = relativeToSchematics(directory.resolve(fileName));
            String taskId = cn.materialstockpile.util.FileTaskId.of(relative);

            String name = null;
            try {
                if (schematic.getMetadata() != null) {
                    name = schematic.getMetadata().getName();
                }
            } catch (Throwable ignored) {
                // 元数据坏了就用文件名
            }
            if (name == null || name.isBlank()) {
                name = cn.materialstockpile.util.FileTaskId.displayName(fileName);
            }
            if (name == null || name.isBlank()) {
                name = "未命名投影";
            }

            // 原理图对象只为算材料而来，算完就让它被回收，不挂进 Litematica 的列表
            return Outcome.ok(ClientOps.task(taskId, name, fileName, needs, fillNeeds,
                    fillSamples, taskBudget()), taskId);
        } catch (Throwable t) {
            return Outcome.error("从文件取材料时出错：" + t);
        }
    }


    /** 把容器内容并进需求表（同一种物品相加，封顶 int 上限）。 */
    /** 按任务 id 在原理图目录里找出对应文件（大小写不敏感，按相对路径归一化比较）。 */
    /**
     * 按当前任务重新算一遍材料（任务 id 不变），用于把新功能算出来的东西补进任务需求，
     * 比如以前建的旧任务缺容器填充物。
     *
     * @return 发出去没有
     */
    public static boolean rebuildCurrentTask() {
        if (!available()) {
            return false;
        }
        cn.materialstockpile.net.Board board = cn.materialstockpile.client.BoardCache.board();
        String id = board == null ? null : board.id;
        if (id == null || id.isBlank()) {
            return false;
        }
        try {
            if (id.startsWith(cn.materialstockpile.util.FileTaskId.PREFIX)) {
                java.nio.file.Path file = findSchematicFile(id);
                if (file == null) {
                    return false;
                }
                Outcome outcome = buildTaskFromFile(file.getParent(), file.getFileName().toString());
                return sendRebuild(outcome, id);
            }
            SchematicPlacement placement = DataManager.getSchematicPlacementManager()
                    .getSelectedSchematicPlacement();
            if (placement == null) {
                return false;
            }
            Outcome outcome = buildTaskFor(placement);
            return sendRebuild(outcome, id);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean sendRebuild(Outcome outcome, String id) {
        if (outcome == null || outcome.failed() || !id.equals(outcome.taskId())) return false;
        // 查看空页不应覆盖另一位玩家维护的建筑材料及分工。只补全空的填充物列表。
        var root = com.google.gson.JsonParser.parseString(outcome.json()).getAsJsonObject();
        if (root.getAsJsonArray("fill").isEmpty()) return false;
        root.addProperty("op", ClientOps.ADD_FILL);
        root.remove("items");
        return NetRoute.send(root.toString());
    }

    private static java.nio.file.Path findSchematicFile(String taskId) {
        try {
            java.nio.file.Path base = DataManager.getSchematicsBaseDirectory();
            if (base == null || !java.nio.file.Files.isDirectory(base)) {
                return null;
            }
            try (java.util.stream.Stream<java.nio.file.Path> stream =
                         java.nio.file.Files.walk(base, 5)) {
                return stream.filter(java.nio.file.Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().toLowerCase(java.util.Locale.ROOT)
                                .endsWith(".litematic"))
                        .filter(path -> taskId.equals(cn.materialstockpile.util.FileTaskId.of(
                                base.relativize(path).toString())))
                        .findFirst()
                        .orElse(null);
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** 统计投影里所有容器的内容物（箱子/木桶/潜影盒/漏斗…）。 */
    /**
     * 统计投影里所有容器的内容物（箱子 / 木桶 / 潜影盒 / 漏斗…）。
     *
     * <p>26.2 的方块实体表返回 {@code CompoundTag}，直接读；26.3 换成了 MaLiLib 的
     * {@code CompoundData}，拿不到 {@code CompoundTag} 时退回「直接读原理图文件」。
     *
     * @param file 原理图文件，可以为 null（内存里的投影没有文件）
     */
    public static void collectContainerContents(LitematicaSchematic schematic,
                                                java.util.Collection<String> regions,
                                                java.nio.file.Path file,
                                                Map<String, Integer> items,
                                                Map<String, net.minecraft.nbt.CompoundTag> samples) {
        if (schematic == null || regions == null || regions.isEmpty() || items == null) {
            return;
        }
        int before = items.size();
        try {
            for (String region : regions) {
                Map<?, ?> entities;
                try {
                    entities = schematic.getBlockEntityMapForRegion(region);
                } catch (Throwable ignored) {
                    continue;
                }
                if (entities == null || entities.isEmpty()) {
                    continue;
                }
                for (Object value : entities.values()) {
                    if (value instanceof net.minecraft.nbt.CompoundTag tag) {
                        cn.materialstockpile.util.ContainerNeeds.countBlockEntity(tag, items, samples);
                    }
                }
            }
        } catch (Throwable t) {
            cn.materialstockpile.MaterialStockpile.LOGGER.warn("[备货板] 读投影方块实体失败", t);
        }
        if (items.size() != before || file == null) {
            return;
        }
        // 26.3：方块实体表不是 CompoundTag 了，直接读文件（格式跨版本稳定）
        try {
            net.minecraft.nbt.CompoundTag root = net.minecraft.nbt.NbtIo.readCompressed(
                    file, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            net.minecraft.nbt.CompoundTag regionsTag = root.getCompoundOrEmpty("Regions");
            for (String regionName : regionsTag.keySet()) {
                net.minecraft.nbt.CompoundTag region = regionsTag.getCompoundOrEmpty(regionName);
                net.minecraft.nbt.ListTag tiles = region.getListOrEmpty("TileEntities");
                for (int i = 0; i < tiles.size(); i++) {
                    if (tiles.get(i) instanceof net.minecraft.nbt.CompoundTag entry) {
                        cn.materialstockpile.util.ContainerNeeds.countBlockEntity(entry, items, samples);
                    }
                }
            }
        } catch (Throwable t) {
            cn.materialstockpile.MaterialStockpile.LOGGER.warn("[备货板] 读原理图文件里的容器失败", t);
        }
    }

    /** 只要数量、不要样本时的入口。 */
    public static Map<String, Integer> collectContainerContents(LitematicaSchematic schematic,
                                                                java.util.Collection<String> regions) {
        Map<String, Integer> items = new java.util.LinkedHashMap<>();
        collectContainerContents(schematic, regions, null, items, null);
        return items;
    }

    private static String relativeToSchematics(java.nio.file.Path file) {
        try {
            java.nio.file.Path base = DataManager.getSchematicsBaseDirectory();
            if (base != null && file.startsWith(base)) {
                return base.relativize(file).toString();
            }
        } catch (Throwable ignored) {
            // 拿不到根目录就退回文件名
        }
        java.nio.file.Path fileName = file.getFileName();
        return fileName == null ? file.toString() : fileName.toString();
    }

    private static Outcome taskFrom(MaterialListBase list, SchematicPlacement placement) {
        if (list == null) {
            return Outcome.error("这个投影没有材料列表。");
        }

        List<MaterialListEntry> entries = list.getMaterialsAll();
        if (entries == null || entries.isEmpty()) {
            // 有些列表是懒计算的，这里催一次
            list.reCreateMaterialList();
            entries = list.getMaterialsAll();
        }
        if (entries == null || entries.isEmpty()) {
            return Outcome.error("材料列表还是空的：在 Litematica 里打开一次「材料列表」让它算完，再点这个按钮。");
        }

        // 上行发送单份清单，服务端只在导入时应用一次倍数。
        int multiplier = Math.max(1, list.getMultiplier());
        Map<String, Integer> needs = needsFromEntries(entries, 1);
        // 容器填充物单独一份：和建筑材料分开认领、分开算缺口（顺便留样本 NBT 给图标）
        Map<String, net.minecraft.nbt.CompoundTag> fillSamples = new java.util.LinkedHashMap<>();
        Map<String, Integer> fillNeeds = new java.util.LinkedHashMap<>();
        if (ClientConfig.get().countContainerContents && placement != null
                && placement.getSchematic() != null) {
            collectContainerContents(placement.getSchematic(),
                    placement.getSchematic().getAreas().keySet(),
                    placement.getSchematicFile(), fillNeeds, fillSamples);
        }
        String taskId = placement != null && placement.getHashId() != null
                ? placement.getHashId().toString()
                : UUID.randomUUID().toString();

        String name = list.getName();
        if (name == null || name.isBlank()) {
            name = placement != null && placement.getName() != null && !placement.getName().isBlank()
                    ? placement.getName()
                    : "当前投影";
        }
        return Outcome.ok(ClientOps.task(taskId, name, schematicFileName(placement), needs,
                fillNeeds, fillSamples, taskBudget(), multiplier), taskId);
    }

    /** 投影放置对应的原理图文件名；内存里建的投影没有文件，返回空串。 */
    private static String schematicFileName(SchematicPlacement placement) {
        if (placement == null) {
            return "";
        }
        try {
            java.nio.file.Path file = placement.getSchematicFile();
            return file == null ? "" : cn.materialstockpile.util.FileName.fromPath(file.toString());
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 把 Litematica 的材料条目压成「物品 id -> 需求数量」。
     *
     * <p>单独抽出来是为了能离线验证：这个过程不需要游戏窗口，纯数据转换。
     *
     * @param entries    材料条目
     * @param multiplier Litematica 材料列表里的倍数（默认 1，玩家可以调）
     */
    public static Map<String, Integer> needsFromEntries(List<MaterialListEntry> entries, int multiplier) {
        Map<String, Integer> needs = new LinkedHashMap<>();
        if (entries == null) {
            return needs;
        }
        int safeMultiplier = Math.max(1, multiplier);
        for (MaterialListEntry entry : entries) {
            if (entry == null) {
                continue;
            }
            ItemStack stack = entry.getStack();
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            String id = cn.materialstockpile.util.ItemIds.of(stack.getItem());
            long total = (long) entry.getCountTotal() * safeMultiplier;
            if (total <= 0) {
                continue;
            }
            int need = (int) Math.min(Integer.MAX_VALUE, total);
            needs.merge(id, need, (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
        }
        return needs;
    }

    /**
     * 把 Litematica 当前选区（框选的一片箱子）做成某份任务的仓库区域报文。
     * 选区有多个子区域时取它们的并集。
     */
    /** 给网络层预留少量余量。 */
    private static int taskBudget() {
        return Payloads.MAX_JSON - 512;
    }

    public static Outcome buildRegion(String taskId) {
        if (!available()) {
            return Outcome.error("没装 Litematica / MaLiLib，没法读选区。");
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return Outcome.error("还没进世界。");
        }
        try {
            SelectionManager manager = DataManager.getSelectionManager();
            AreaSelection selection = manager == null ? null : manager.getCurrentSelection();
            if (selection == null) {
                return Outcome.error("没有选区：先用 Litematica 选区模式框一片箱子（两个角都点上）。");
            }
            List<Box> boxes = selection.getAllSubRegionBoxes();
            if (boxes == null || boxes.isEmpty()) {
                return Outcome.error("当前选区还没有框住任何东西。");
            }

            int minX = Integer.MAX_VALUE;
            int minY = Integer.MAX_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int maxY = Integer.MIN_VALUE;
            int maxZ = Integer.MIN_VALUE;
            boolean any = false;

            for (Box box : boxes) {
                if (box == null) {
                    continue;
                }
                BlockPos first = box.getPos1();
                BlockPos second = box.getPos2();
                if (first == null || second == null) {
                    continue;
                }
                any = true;
                minX = Math.min(minX, Math.min(first.getX(), second.getX()));
                minY = Math.min(minY, Math.min(first.getY(), second.getY()));
                minZ = Math.min(minZ, Math.min(first.getZ(), second.getZ()));
                maxX = Math.max(maxX, Math.max(first.getX(), second.getX()));
                maxY = Math.max(maxY, Math.max(first.getY(), second.getY()));
                maxZ = Math.max(maxZ, Math.max(first.getZ(), second.getZ()));
            }

            if (!any) {
                return Outcome.error("选区里没有完整的两个角点。");
            }

            String dim = minecraft.level.dimension().identifier().toString();
            return Outcome.ok(ClientOps.region(taskId, dim, new int[]{minX, minY, minZ, maxX, maxY, maxZ}), taskId);
        } catch (Throwable t) {
            return Outcome.error("读选区时出错：" + t);
        }
    }
}
