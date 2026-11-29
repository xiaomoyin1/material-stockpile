package cn.materialstockpile.client;

/**
 * Litematica 主菜单的列位置计算（纯数学，方便离线校验）。
 *
 * <p>主菜单的三列：
 * <ul>
 *   <li>第 1 列 x = 12（投影放置、加载原理图…）</li>
 *   <li>第 2 列 x = 12 + width + 20（配置菜单、原理图管理器…）</li>
 *   <li>第 3 列 x = 52 + width * 2（Syncmatica 放「Syncmatics 菜单」的地方）</li>
 * </ul>
 *
 * <p>我们要把「备货板」插在第 2 列和第 3 列之间，就得把第 3 列整体右移一格。
 */
public final class MenuLayout {
    /** 第 3 列（Syncmatica）的起点公式常数。 */
    public static final int SYNC_COLUMN_BASE = 52;
    /** Litematica 自己的列间距。 */
    public static final int COLUMN_GAP = 20;
    /** 按钮高度，顺便当作纵向基准。 */
    public static final int BUTTON_Y = 30;

    private MenuLayout() {
    }

    /** 第 3 列的起始 x（Syncmatica 用的公式）。 */
    public static int syncColumnX(int buttonWidth) {
        return SYNC_COLUMN_BASE + buttonWidth * 2;
    }

    /** 第 2 列起始 x，用于判断某个按钮是不是已经在我们的右侧。 */
    public static int secondColumnX(int buttonWidth) {
        return 12 + buttonWidth + COLUMN_GAP;
    }

    /** 把我们的按钮插进去后，原来第 3 列的按钮要被右移这么多。 */
    public static int shiftAmount(int buttonWidth) {
        return buttonWidth + COLUMN_GAP;
    }

    /** 插完之后最右边那个按钮的右边界，用来判断窗口放不放得下。 */
    public static int requiredRightEdge(int buttonWidth) {
        int slotX = syncColumnX(buttonWidth);
        return slotX + shiftAmount(buttonWidth) + buttonWidth + 2 * COLUMN_GAP;
    }

    /** 宽度为 0 之类的异常输入时给个兜底，避免算出负的 x。 */
    public static int sanitizeButtonWidth(int buttonWidth) {
        return Math.max(80, buttonWidth);
    }
}
