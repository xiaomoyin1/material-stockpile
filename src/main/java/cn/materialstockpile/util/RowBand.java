package cn.materialstockpile.util;

/**
 * 把一段拖拽区域（屏幕坐标的上下边界）换算成列表里的行号区间。
 *
 * <p>列表是「面板顶部 + 2px 内边距 - 滚动偏移」这样的几何，这里只做纯数学，
 * 方便离线把边界情况都验掉（拖到面板外面、列表为空、滚动到中间…）。
 */
public final class RowBand {
    /** 行内容区相对面板顶部的偏移（和 draw/click 里的 +2 保持一致）。 */
    public static final int CONTENT_INSET = 2;

    private RowBand() {
    }

    /** 按下时固定列表内容坐标。滚轮移动列表后，框选起点仍跟随原来的那一行。 */
    public record Anchor(int contentY) {
        public int screenY(int listTop, int scrollOffset) {
            return listTop + CONTENT_INSET + contentY - scrollOffset;
        }
    }

    public static Anchor start(int screenY, int listTop, int scrollOffset) {
        return new Anchor(screenY - listTop - CONTENT_INSET + scrollOffset);
    }

    /**
     * @return {@code {first, last}}（含两端）；没覆盖到任何行时返回 {@code {-1, -1}}
     */
    public static int[] range(int bandStartY, int bandEndY, int listTop, int scrollOffset,
                              int rowHeight, int rowCount) {
        if (rowHeight <= 0 || rowCount <= 0) {
            return new int[]{-1, -1};
        }
        int top = Math.min(bandStartY, bandEndY);
        int bottom = Math.max(bandStartY, bandEndY);

        int first = Math.floorDiv(top - listTop - CONTENT_INSET + scrollOffset, rowHeight);
        int last = Math.floorDiv(bottom - listTop - CONTENT_INSET + scrollOffset, rowHeight);

        if (first < 0) {
            first = 0;
        }
        if (last >= rowCount) {
            last = rowCount - 1;
        }
        if (first >= rowCount || last < 0 || first > last) {
            return new int[]{-1, -1};
        }
        return new int[]{first, last};
    }

    public static boolean covers(int[] range, int index) {
        return range != null && range.length >= 2 && range[0] >= 0 && index >= range[0] && index <= range[1];
    }
}
