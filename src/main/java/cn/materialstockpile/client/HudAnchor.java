package cn.materialstockpile.client;

import java.util.Locale;

/**
 * HUD 贴哪个角、贴多少边距。
 *
 * <p>刻意做成不依赖任何 Minecraft 类型的纯函数（坐标计算部分），
 * 这样才能在离线校验里把四个角都穷举一遍，不用开游戏。
 */
public final class HudAnchor {
    public static final String TOP_LEFT = "top_left";
    public static final String TOP_CENTER = "top_center";
    public static final String TOP_RIGHT = "top_right";
    public static final String BOTTOM_LEFT = "bottom_left";
    public static final String BOTTOM_CENTER = "bottom_center";
    public static final String BOTTOM_RIGHT = "bottom_right";

    /** 默认贴在右下角。 */
    public static final String DEFAULT = BOTTOM_RIGHT;

    private HudAnchor() {
    }

    /** 认不出来的值一律退回默认锚点，免得手改配置把 HUD 弄丢到屏幕外。 */
    public static String normalize(String value) {
        if (value == null) {
            return DEFAULT;
        }
        String lower = value.trim().toLowerCase(Locale.ROOT);
        return switch (lower) {
            case TOP_LEFT, TOP_CENTER, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT -> lower;
            // 配置面板里的「居中」= 贴底的居中
            case "center" -> BOTTOM_CENTER;
            default -> DEFAULT;
        };
    }

    /**
     * 算面板左上角坐标。
     *
     * @param canvasWidth  画布宽度（已经除过 HUD 缩放）
     * @param canvasHeight 画布高度（同上）
     * @param panelWidth   面板宽度
     * @param panelHeight  面板高度
     */
    public static int[] compute(String anchor, int canvasWidth, int canvasHeight,
                                int panelWidth, int panelHeight, int marginX, int marginY) {
        int x;
        int y;
        switch (normalize(anchor)) {
            case TOP_LEFT -> {
                x = marginX;
                y = marginY;
            }
            case TOP_CENTER -> {
                x = (canvasWidth - panelWidth) / 2;
                y = marginY;
            }
            case TOP_RIGHT -> {
                x = canvasWidth - panelWidth - marginX;
                y = marginY;
            }
            case BOTTOM_LEFT -> {
                x = marginX;
                y = canvasHeight - panelHeight - marginY;
            }
            case BOTTOM_CENTER -> {
                x = (canvasWidth - panelWidth) / 2;
                y = canvasHeight - panelHeight - marginY;
            }
            default -> {
                x = canvasWidth - panelWidth - marginX;
                y = canvasHeight - panelHeight - marginY;
            }
        }
        // 面板比屏幕还大时（小窗口 + 大缩放）不要跑到负坐标去
        return new int[]{Math.max(0, x), Math.max(0, y)};
    }

    /** 点一下切换顺序：右下 -> 下中 -> 左下 -> 左上 -> 上中 -> 右上 -> 右下。 */
    public static String next(String anchor) {
        return switch (normalize(anchor)) {
            case TOP_LEFT -> TOP_CENTER;
            case TOP_CENTER -> TOP_RIGHT;
            case TOP_RIGHT -> BOTTOM_RIGHT;
            case BOTTOM_CENTER -> BOTTOM_LEFT;
            case BOTTOM_LEFT -> TOP_LEFT;
            default -> BOTTOM_CENTER;
        };
    }

    /** 界面上显示的中文名。 */
    public static String displayName(String anchor) {
        return switch (normalize(anchor)) {
            case TOP_LEFT -> "左上";
            case TOP_CENTER -> "上中";
            case TOP_RIGHT -> "右上";
            case BOTTOM_LEFT -> "左下";
            case BOTTOM_CENTER -> "下中";
            default -> "右下";
        };
    }
}
