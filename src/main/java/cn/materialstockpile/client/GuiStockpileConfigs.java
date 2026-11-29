package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.registry.Registry;
import fi.dy.masa.malilib.util.data.ModInfo;
import fi.dy.masa.malilib.util.StringUtils;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;

/**
 * 配置面板：和 Litematica 的配置页用同一个 MaLiLib 底座（{@link GuiConfigsBase}），
 * 所以外观、hover 说明、每项的重置按钮、以及快捷键那一行的「点击改键」都是同一套手感。
 *
 * <p>改动即时生效：面板里一改，就写回 client JSON 并同步键位对象，不用重启。
 */
public final class GuiStockpileConfigs extends GuiConfigsBase {
    /** 模组列表里显示的名字：固定英文，和 Litematica / MiniHUD 那些保持一致。 */
    public static final String DISPLAY_NAME = "Material Stockpile";

    public GuiStockpileConfigs(Screen parent) {
        super(10, 50, MaterialStockpile.MOD_ID, parent, "material_stockpile.gui.configs.title");
    }

    @Override
    public List<ConfigOptionWrapper> getConfigs() {
        List<ConfigOptionWrapper> list = new ArrayList<>();
        list.add(new ConfigOptionWrapper(StringUtils.translate("material_stockpile.gui.configs.section.hotkeys")));
        list.addAll(ConfigOptionWrapper.createFor(StockpileConfigs.HOTKEY_OPTIONS));
        list.add(new ConfigOptionWrapper(StringUtils.translate("material_stockpile.gui.configs.section.hud")));
        list.addAll(ConfigOptionWrapper.createFor(StockpileConfigs.HUD_OPTIONS));
        return list;
    }

    @Override
    protected void onSettingsChanged() {
        super.onSettingsChanged();
        try {
            ClientConfig config = ClientConfig.get();
            StockpileConfigs.applyTo(config);
            ClientConfig.save();
            Keybinds.onConfigReloaded();
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 应用配置面板改动失败", t);
        }
    }

    @Override
    protected int getConfigWidth() {
        return 180;
    }

    @Override
    protected boolean useKeybindSearch() {
        return true;
    }

    /** 面板里的分组标题（给测试/文档引用）。 */
    static List<IConfigBase> allOptions() {
        List<IConfigBase> all = new ArrayList<>(StockpileConfigs.HOTKEY_OPTIONS);
        all.addAll(StockpileConfigs.HUD_OPTIONS);
        return all;
    }

    /**
     * 注册到 MaLiLib 的配置界面总表。
     *
     * <p>注册之后，MaLiLib 配置页左上角那个模组下拉（Litematica / MiniHUD / Tweakeroo … 那个列表）
     * 里就会出现我们这一项，点一下直接跳到本模组的配置面板。
     *
     * <p>名字固定用英文 {@code Material Stockpile}：这个列表里其它模组都是英文名，
     * 而且它不跟随游戏语言（MaLiLib 不翻译模组名），写成中文只会让列表混排。
     */
    public static void register() {
        try {
            Registry.CONFIG_SCREEN.registerConfigScreenFactory(new ModInfo(
                    MaterialStockpile.MOD_ID,
                    DISPLAY_NAME,
                    () -> new GuiStockpileConfigs(null)));
            MaterialStockpile.LOGGER.info("[备货板] 已注册配置界面到 MaLiLib 模组列表（{}）", DISPLAY_NAME);
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 注册配置界面失败（不影响快捷键打开）", t);
        }
    }
}
