package cn.materialstockpile.client;

import java.util.List;

/** 根据主菜单已有的按钮找出第三列第三行。坐标均为缩放后的 GUI 单位。 */
public final class MenuLayout {
    private static final int LEFT = 12;
    private static final int FIRST_Y = 30;
    private static final int ROW_STEP = 22;
    private static final int COLUMN_GAP = 20;
    private static final int MARGIN = 8;

    private MenuLayout() {
    }

    public record Slot(int x, int y, int width, int height) {
        private boolean overlaps(Slot other) {
            return x < other.x + other.width && x + width > other.x
                    && y < other.y + other.height && y + height > other.y;
        }
    }

    /** 沿用「加载原理图」的尺寸。冲突时只下移自己的按钮，放不下就保留快捷键。 */
    public static Slot findSlot(List<Slot> buttons, int screenWidth, int screenHeight) {
        int thirdY = FIRST_Y + 2 * ROW_STEP;
        for (Slot anchor : buttons) {
            if (anchor.x != LEFT || anchor.y != thirdY || anchor.width <= 0 || anchor.height <= 0) {
                continue;
            }
            int x = anchor.x + 2 * (anchor.width + COLUMN_GAP);
            if (x + anchor.width > screenWidth - MARGIN) {
                return null;
            }
            for (int y = anchor.y; y + anchor.height <= screenHeight - MARGIN; y += ROW_STEP) {
                Slot candidate = new Slot(x, y, anchor.width, anchor.height);
                if (buttons.stream().noneMatch(candidate::overlaps)) {
                    return candidate;
                }
            }
            return null;
        }
        return null;
    }
}
