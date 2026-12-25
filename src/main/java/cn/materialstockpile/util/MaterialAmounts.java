package cn.materialstockpile.util;

import cn.materialstockpile.net.Board;
import java.util.List;
import java.util.function.ToIntFunction;

/** 每种材料的显示单位。只格式化界面文字，不改变需求、库存或认领数量。 */
public final class MaterialAmounts {
    private MaterialAmounts() {}

    public static boolean isBucket(String id) {
        return switch (ItemSignature.baseId(id)) {
            case "minecraft:powder_snow_bucket", "minecraft:lava_bucket", "minecraft:water_bucket" -> true;
            default -> false;
        };
    }

    public static String count(String id, long amount) {
        return ItemIds.count(amount) + (isBucket(id) ? " 桶" : "");
    }

    public static String hud(String id, long amount, boolean boxes, int stackSize) {
        if (isBucket(id)) return ItemIds.count(amount) + " 桶";
        return boxes ? BoxMath.compact(amount, stackSize) : ItemIds.count(amount);
    }

    /** HUD 汇总只遍历已经过滤的行。桶单独相加，避免既算成盒又计入桶数。 */
    public record Totals(String missing, String required) {}

    public static Totals totals(List<Board.Row> building, List<Board.Row> fill, boolean boxes,
                                ToIntFunction<String> stackSize) {
        long buckets = 0, neededBuckets = 0, other = 0, neededOther = 0;
        for (var rows : List.of(building, fill)) {
            for (Board.Row row : rows) {
                if (isBucket(row.id())) {
                    buckets += row.missing();
                    neededBuckets += row.need();
                } else if (boxes) {
                    int stack = stackSize.applyAsInt(row.id());
                    other += BoxMath.boxesFor(row.missing(), stack);
                    neededOther += BoxMath.boxesFor(row.need(), stack);
                } else {
                    other += row.missing();
                    neededOther += row.need();
                }
            }
        }
        return new Totals(summary(other, buckets, boxes), summary(neededOther, neededBuckets, boxes));
    }

    private static String summary(long other, long buckets, boolean boxes) {
        String normal = boxes ? other + " 盒" : ItemIds.count(other);
        if (buckets == 0) return normal;
        String filled = ItemIds.count(buckets) + " 桶";
        if (other == 0) return filled;
        return normal + (boxes ? " + " : " 个 + ") + filled;
    }
}
