package cn.materialstockpile.util;

/**
 * 滚动条拖动换算：鼠标在轨道上移动多少像素 -> 列表滚动多少像素。
 *
 * <p>纯数学，方便离线下把「拖到底 / 拖过头 / 内容不够长」这些情况都验掉。
 */
public final class ScrollBar {
    /** 切换标签时保留各自偏移。切换任务才同时复位。 */
    public static final class Pages {
        private int build, fill;

        public int get(boolean container) {
            return container ? fill : build;
        }

        public int set(boolean container, int offset, int max) {
            int value = Math.max(0, Math.min(offset, max));
            if (container) fill = value;
            else build = value;
            return value;
        }

        public void reset() {
            build = fill = 0;
        }
    }

    private ScrollBar() {
    }

    /**
     * @param startScroll 按下时已经滚到哪
     * @param deltaY      鼠标相对按下位置的纵向位移
     * @param trackHeight 轨道高度（面板内容区）
     * @param barHeight   滑块高度
     * @param scrollRange 最多能滚多少（内容高度 - 可视高度）
     * @return 新的滚动偏移（已夹在 0..scrollRange）
     */
    public static int scrollForDrag(int startScroll, int deltaY, int trackHeight, int barHeight, int scrollRange) {
        if (scrollRange <= 0) {
            return 0;
        }
        int movable = Math.max(1, trackHeight - barHeight);
        long target = (long) startScroll + Math.round((double) deltaY * scrollRange / movable);
        return (int) Math.max(0, Math.min(scrollRange, target));
    }
}
