package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.config.options.ConfigBoolean;
import fi.dy.masa.malilib.config.options.ConfigDouble;
import fi.dy.masa.malilib.config.options.ConfigHotkey;
import fi.dy.masa.malilib.config.options.ConfigInteger;
import fi.dy.masa.malilib.config.options.ConfigOptionList;
import java.util.List;

/**
 * 配置面板里的配置项（MaLiLib 的 ConfigBase 体系，和 Litematica 的配置页同一套控件）。
 *
 * <p>这里只是「面板上的视图」：真正的持久化仍然是 {@code config/material_stockpile-client.json}。
 * 打开面板时 {@link #loadFrom(ClientConfig)} 把文件值灌进来，改动后
 * {@link #applyTo(ClientConfig)} 再写回去，所以两种改法（手改 JSON / 面板点）都能生效。
 */
public final class StockpileConfigs {
    private static final String HOTKEY_CATEGORY = MaterialStockpile.MOD_ID + ".config.hotkeys";
    private static final String HUD_CATEGORY = MaterialStockpile.MOD_ID + ".config.hud";

    // ---- 快捷键 ----
    public static final ConfigHotkey OPEN_KEY =
            new ConfigHotkey("openKey", "M,Z").apply(HOTKEY_CATEGORY);
    public static final ConfigHotkey CONFIGS_KEY =
            new ConfigHotkey("openConfigs", "M,X").apply(HOTKEY_CATEGORY);
    public static final ConfigHotkey HIGHLIGHT_KEY =
            new ConfigHotkey("highlightKey", "").apply(HOTKEY_CATEGORY);
    public static final ConfigHotkey REGION_KEY =
            new ConfigHotkey("regionKey", "LEFT_SHIFT,C").apply(HOTKEY_CATEGORY);

    // ---- HUD ----
    public static final ConfigBoolean HUD_ENABLED =
            new ConfigBoolean("hudEnabled", true).apply(HUD_CATEGORY);
    public static final ConfigBoolean HUD_SHOW_ICONS =
            new ConfigBoolean("hudShowIcons", true).apply(HUD_CATEGORY);
    public static final ConfigBoolean HUD_SHOW_BAR =
            new ConfigBoolean("hudShowBar", true).apply(HUD_CATEGORY);
    public static final ConfigBoolean HUD_CLAIMS_FIRST =
            new ConfigBoolean("hudClaimsFirst", true).apply(HUD_CATEGORY);
    /** 背包里带着的材料也算进「已收集」。 */
    /** 投影里容器要装的东西也算进这份任务的备货需求。 */
    public static final ConfigBoolean COUNT_CONTAINER_CONTENTS =
            new ConfigBoolean("countContainerContents", true).apply(HUD_CATEGORY);
    public static final ConfigBoolean COUNT_CARRIED =
            new ConfigBoolean("countCarried", true).apply(HUD_CATEGORY);
    public static final ConfigBoolean HUD_ONLY_MY_CLAIMS =
            new ConfigBoolean("hudOnlyMyClaims", true).apply(HUD_CATEGORY);
    public static final ConfigBoolean COLLECT_CURRENT_PAGE =
            new ConfigBoolean("collectCurrentPage", true).apply(HUD_CATEGORY);
    public static final ConfigBoolean COLLECT_ONLY_MY_CLAIMS =
            new ConfigBoolean("collectOnlyMyClaims", true).apply(HUD_CATEGORY);
    public static final ConfigBoolean COMPLETION_NOTICE =
            new ConfigBoolean("completionNotice", true).apply(HUD_CATEGORY);
    /**
     * 缺口是否按潜影盒显示。
     *
     * <p>这个开关**故意不放进面板**（用户要求面板里不显示），但功能保留：
     * 值仍然参与 load/apply 往返，手改 JSON 的 {@code hudCountMode}（boxes / items）照常生效。
     */
    public static final ConfigBoolean HUD_COUNT_IN_BOXES =
            new ConfigBoolean("hudCountInBoxes", true).apply(HUD_CATEGORY);
    public static final ConfigInteger HUD_ROWS =
            new ConfigInteger("hudRows", 8, 1, 40).apply(HUD_CATEGORY);
    public static final ConfigDouble HUD_SCALE =
            new ConfigDouble("hudScale", 1.0, 0.5, 3.0, true).apply(HUD_CATEGORY);
    public static final ConfigOptionList HUD_ANCHOR =
            new ConfigOptionList("hudAnchor", AnchorEntry.BOTTOM_RIGHT).apply(HUD_CATEGORY);
    public static final ConfigInteger HUD_MARGIN_X =
            new ConfigInteger("hudMarginX", 4, 0, 400).apply(HUD_CATEGORY);
    public static final ConfigInteger HUD_MARGIN_Y =
            new ConfigInteger("hudMarginY", 4, 0, 400).apply(HUD_CATEGORY);

    /** 面板「快捷键」分组的顺序。 */
    public static final List<IConfigBase> HOTKEY_OPTIONS = List.of(OPEN_KEY, CONFIGS_KEY, REGION_KEY, HIGHLIGHT_KEY);

    /** 面板「HUD」分组的顺序。 */
    public static final List<IConfigBase> HUD_OPTIONS = List.of(
            HUD_ENABLED, COUNT_CARRIED, COUNT_CONTAINER_CONTENTS, HUD_ONLY_MY_CLAIMS, HUD_CLAIMS_FIRST,
            COLLECT_CURRENT_PAGE, COLLECT_ONLY_MY_CLAIMS, COMPLETION_NOTICE,
            HUD_SHOW_ICONS, HUD_SHOW_BAR,
            HUD_ROWS, HUD_SCALE, HUD_ANCHOR, HUD_MARGIN_X, HUD_MARGIN_Y);

    private StockpileConfigs() {
    }

    /** 把 JSON 里的值灌进面板（和键位对象）。 */
    public static void loadFrom(ClientConfig config) {
        if (config == null) {
            return;
        }
        OPEN_KEY.setValueFromString(config.openKey);
        CONFIGS_KEY.setValueFromString(config.configsKey);
        REGION_KEY.setValueFromString(config.regionKey);
        HIGHLIGHT_KEY.setValueFromString(config.highlightKey);

        HUD_ENABLED.setBooleanValue(config.hudEnabled);
        HUD_SHOW_ICONS.setBooleanValue(config.hudShowIcons);
        HUD_SHOW_BAR.setBooleanValue(config.hudShowBar);
        HUD_CLAIMS_FIRST.setBooleanValue(config.hudClaimsFirst);
        COUNT_CONTAINER_CONTENTS.setBooleanValue(config.countContainerContents);
        COUNT_CARRIED.setBooleanValue(config.countCarried);
        HUD_ONLY_MY_CLAIMS.setBooleanValue(config.hudOnlyMyClaims);
        COLLECT_CURRENT_PAGE.setBooleanValue(config.collectCurrentPage);
        COLLECT_ONLY_MY_CLAIMS.setBooleanValue(config.collectOnlyMyClaims);
        COMPLETION_NOTICE.setBooleanValue(config.completionNotice);
        HUD_COUNT_IN_BOXES.setBooleanValue(!"items".equalsIgnoreCase(config.hudCountMode));
        HUD_ROWS.setIntegerValue(config.hudRows);
        HUD_SCALE.setDoubleValue(config.hudScale);
        HUD_ANCHOR.setOptionListValue(AnchorEntry.byId(config.hudAnchor));
        HUD_MARGIN_X.setIntegerValue(config.hudMarginX);
        HUD_MARGIN_Y.setIntegerValue(config.hudMarginY);
    }

    /** 把面板上的值写回 JSON 模型（调用方负责 save）。 */
    public static void applyTo(ClientConfig config) {
        if (config == null) {
            return;
        }
        config.openKey = OPEN_KEY.getStringValue();
        config.configsKey = CONFIGS_KEY.getStringValue();
        config.regionKey = REGION_KEY.getStringValue();
        config.highlightKey = HIGHLIGHT_KEY.getStringValue();

        config.hudEnabled = HUD_ENABLED.getBooleanValue();
        config.hudShowIcons = HUD_SHOW_ICONS.getBooleanValue();
        config.hudShowBar = HUD_SHOW_BAR.getBooleanValue();
        config.hudClaimsFirst = HUD_CLAIMS_FIRST.getBooleanValue();
        config.countContainerContents = COUNT_CONTAINER_CONTENTS.getBooleanValue();
        config.countCarried = COUNT_CARRIED.getBooleanValue();
        config.hudOnlyMyClaims = HUD_ONLY_MY_CLAIMS.getBooleanValue();
        config.collectCurrentPage = COLLECT_CURRENT_PAGE.getBooleanValue();
        config.collectOnlyMyClaims = COLLECT_ONLY_MY_CLAIMS.getBooleanValue();
        config.completionNotice = COMPLETION_NOTICE.getBooleanValue();
        config.hudCountMode = HUD_COUNT_IN_BOXES.getBooleanValue() ? "boxes" : "items";
        config.hudRows = Math.max(1, Math.min(40, HUD_ROWS.getIntegerValue()));
        config.hudScale = Math.max(0.5, Math.min(3.0, HUD_SCALE.getDoubleValue()));
        config.hudAnchor = HudAnchor.normalize(HUD_ANCHOR.getOptionListValue().getStringValue());
        config.hudMarginX = Math.max(0, Math.min(400, HUD_MARGIN_X.getIntegerValue()));
        config.hudMarginY = Math.max(0, Math.min(400, HUD_MARGIN_Y.getIntegerValue()));
    }
}
