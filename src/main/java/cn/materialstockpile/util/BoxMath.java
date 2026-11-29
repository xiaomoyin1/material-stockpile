package cn.materialstockpile.util;

/**
 * 把「还差多少个」换算成「还差多少潜影盒」。
 *
 * <p>一盒 = 27 格 × 每格堆叠数（石头 64、末影珍珠 16、工具 1），
 * 所以同一种物品的「一盒」容量是不一样的——必须按物品自己的堆叠上限算。
 *
 * <p>纯数学，不碰 Minecraft 类型（堆叠上限由调用方查好传进来），方便离线校验。
 */
public final class BoxMath {
    /** 一个潜影盒 27 格。 */
    public static final int SLOTS_PER_BOX = 27;

    private BoxMath() {
    }

    /** 一盒能装多少个这种物品。 */
    public static int capacity(int maxStackSize) {
        return SLOTS_PER_BOX * Math.max(1, maxStackSize);
    }

    /** 装下 {@code items} 个需要几盒（向上取整；0 个就是 0 盒）。 */
    public static int boxesFor(long items, int maxStackSize) {
        if (items <= 0) {
            return 0;
        }
        long capacity = capacity(maxStackSize);
        // 先除后补，避免 items + capacity - 1 在超大数量下溢出
        long boxes = items / capacity + (items % capacity == 0L ? 0L : 1L);
        return (int) Math.min(Integer.MAX_VALUE, boxes);
    }

    /**
     * HUD 上那一小段文字：**先数满盒，剩下的再拆成「组」和「个」**。
     *
     * <p>例如还差 9,000 个石头（一盒 1728、一组 64）：
     * {@code 9000 = 5×1728 + 5×64 + 40} → {@code 5 盒 + 5 组 + 40 个}。
     * 不足一盒就只写组/个；只有个位数就只写「N 个」；正好满盒就只写「N 盒」。
     *
     * @param items        还差多少个
     * @param maxStackSize 这种物品的堆叠上限（1 表示一组就是一个，直接按个算）
     */
    public static String format(long items, int maxStackSize) {
        if (items <= 0) {
            return "0";
        }
        int stack = Math.max(1, maxStackSize);
        long capacity = capacity(stack);
        long boxes = items / capacity;
        long rest = items % capacity;

        long stacks = 0;
        long left = rest;
        if (stack > 1) {
            stacks = rest / stack;
            left = rest % stack;
        }

        StringBuilder builder = new StringBuilder();
        if (boxes > 0) {
            builder.append(boxes).append(" 盒");
        }
        if (stacks > 0) {
            appendPart(builder, stacks + " 组");
        }
        if (left > 0 || builder.length() == 0) {
            appendPart(builder, left + " 个");
        }
        return builder.toString();
    }

    /**
     * HUD 用的紧凑写法（对齐投影材料列表那种「多少盒」的感觉，但最多两段）：
     * <ul>
     *   <li>不到一组：直接给个数（{@code 8}）；</li>
     *   <li>不够一盒：{@code 2 组 + 24}；</li>
     *   <li>整盒：{@code 3 盒}；不够整盒：{@code 3 盒 + 40}。</li>
     * </ul>
     */
    public static String compact(long items, int maxStackSize) {
        if (items <= 0) {
            return "0";
        }
        int stack = Math.max(1, maxStackSize);
        long capacity = capacity(stack);
        long boxes = items / capacity;
        long rest = items % capacity;
        if (boxes > 0) {
            return rest == 0 ? boxes + " 盒" : boxes + " 盒 + " + rest;
        }
        if (items < stack) {
            return Long.toString(items);
        }
        long stacks = items / stack;
        long left = items % stack;
        return left == 0 ? stacks + " 组" : stacks + " 组 + " + left;
    }

    private static void appendPart(StringBuilder builder, String part) {
        if (builder.length() > 0) {
            builder.append(" + ");
        }
        builder.append(part);
    }
}