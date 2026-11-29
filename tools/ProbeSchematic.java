import cn.materialstockpile.util.ContainerNeeds;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

/** 离线诊断：读一份 .litematic，打印方块实体 NBT 结构 + ContainerNeeds 的结果。 */
public final class ProbeSchematic {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        Path file = Path.of(args[0]);
        CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        CompoundTag regions = root.getCompoundOrEmpty("Regions");

        Map<String, Integer> all = new LinkedHashMap<>();
        int dumpedShulker = 0;
        for (String regionName : regions.keySet()) {
            CompoundTag region = regions.getCompoundOrEmpty(regionName);
            ListTag tiles = region.getListOrEmpty("TileEntities");
            for (int i = 0; i < tiles.size(); i++) {
                if (!(tiles.get(i) instanceof CompoundTag entry)) {
                    continue;
                }
                if (dumpedShulker < 1) {
                    ListTag items = entry.getListOrEmpty("Items");
                    for (int k = 0; k < items.size(); k++) {
                        if (items.get(k) instanceof CompoundTag it
                                && "minecraft:shulker_box".equals(it.getStringOr("id", ""))) {
                            String s = it.toString();
                            System.out.println("潜影盒物品 keys = " + it.keySet());
                            System.out.println("    " + (s.length() > 700 ? s.substring(0, 700) : s));
                            dumpedShulker++;
                            break;
                        }
                    }
                }
                ContainerNeeds.countBlockEntity(entry, all);
            }
        }

        System.out.println("---- ContainerNeeds 结果 ----");
        all.entrySet().stream().sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .forEach(e -> System.out.println("  " + e.getKey() + " = " + e.getValue()));
        System.out.println("种类数 = " + all.size());
    }

    private ProbeSchematic() {
    }
}
