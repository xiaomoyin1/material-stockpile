package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import fi.dy.masa.malilib.config.IConfigOptionListEntry;
import fi.dy.masa.malilib.util.StringUtils;

/**
 * 配置面板里「HUD 位置」下拉框的六个选项。
 *
 * <p>没有复用 MaLiLib 的 {@code HudAlignment}，因为那个只有四角 + 居中，
 * 而我们支持六个位置（多了上中 / 下中），自己列一份才不会出现选了「居中」却跑到右下角的情况。
 */
public enum AnchorEntry implements IConfigOptionListEntry {
    TOP_LEFT(HudAnchor.TOP_LEFT),
    TOP_CENTER(HudAnchor.TOP_CENTER),
    TOP_RIGHT(HudAnchor.TOP_RIGHT),
    BOTTOM_LEFT(HudAnchor.BOTTOM_LEFT),
    BOTTOM_CENTER(HudAnchor.BOTTOM_CENTER),
    BOTTOM_RIGHT(HudAnchor.BOTTOM_RIGHT);

    private final String id;

    AnchorEntry(String id) {
        this.id = id;
    }

    public String id() {
        return this.id;
    }

    @Override
    public String getStringValue() {
        return this.id;
    }

    @Override
    public String getDisplayName() {
        return StringUtils.translate(MaterialStockpile.MOD_ID + ".config.anchor." + this.id);
    }

    @Override
    public IConfigOptionListEntry cycle(boolean forward) {
        AnchorEntry[] values = values();
        return values[Math.floorMod(this.ordinal() + (forward ? 1 : -1), values.length)];
    }

    @Override
    public IConfigOptionListEntry fromString(String value) {
        return byId(value);
    }

    /** 字符串锚点 -> 下拉项；认不出来的回到右下角。 */
    public static AnchorEntry byId(String id) {
        String normalized = HudAnchor.normalize(id);
        for (AnchorEntry entry : values()) {
            if (entry.id.equals(normalized)) {
                return entry;
            }
        }
        return BOTTOM_RIGHT;
    }
}
