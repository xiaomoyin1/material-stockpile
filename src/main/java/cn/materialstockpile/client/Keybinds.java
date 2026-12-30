package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.ClientOps;
import fi.dy.masa.malilib.event.InputEventHandler;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.hotkeys.IHotkeyCallback;
import fi.dy.masa.malilib.hotkeys.IKeybind;
import fi.dy.masa.malilib.hotkeys.IKeybindManager;
import fi.dy.masa.malilib.hotkeys.IKeybindProvider;
import fi.dy.masa.malilib.hotkeys.KeyAction;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * 可在面板中自行绑定，仓库高亮默认未绑定。
 * <ul>
 *   <li>{@code openKey}（默认 M + Z）——打开备货板界面；</li>
 *   <li>{@code regionKey}（默认左 Shift + C）——把 Litematica 当前选区设成「当前选中任务」的仓库，
 *       不用开界面，框完直接按。</li>
 *   <li>{@code highlightKey}（默认未绑定）开关当前仓库的容器轮廓。</li>
 * </ul>
 *
 * <p>复用 MaLiLib 自己的热键系统（和 Litematica 同一套），改完配置热重载即可生效。
 */
public final class Keybinds {
    private static IKeybind openPanel;
    private static IKeybind openConfigs;
    private static IKeybind setRegion;
    private static IKeybind highlight;

    private Keybinds() {
    }

    public static void init() {
        try {
            // 键位对象由配置面板持有：面板里改键 = 这里立刻生效
            openPanel = StockpileConfigs.OPEN_KEY.getKeybind();
            openPanel.setCallback(new OpenPanelCallback());

            openConfigs = StockpileConfigs.CONFIGS_KEY.getKeybind();
            openConfigs.setCallback(new OpenConfigsCallback());

            setRegion = StockpileConfigs.REGION_KEY.getKeybind();
            setRegion.setCallback(new SetRegionCallback());

            highlight = StockpileConfigs.HIGHLIGHT_KEY.getKeybind();
            highlight.setCallback((action, bind) -> {
                if (action != KeyAction.PRESS || ClientConfig.get().highlightKey.isBlank()) return false;
                Minecraft mc = Minecraft.getInstance();
                if (mc.player == null || mc.level == null || HudVisibility.hasScreen(mc)) return false;
                message(WarehouseHighlight.toggle(mc, BoardCache.board()));
                return true;
            });

            InputEventHandler.getKeybindManager().registerKeybindProvider(new IKeybindProvider() {
                @Override
                public void addKeysToMap(IKeybindManager manager) {
                    manager.addKeybindToMap(openPanel);
                    manager.addKeybindToMap(openConfigs);
                    manager.addKeybindToMap(setRegion);
                    manager.addKeybindToMap(highlight);
                }

                @Override
                public void addHotkeys(IKeybindManager manager) {
                    // 不需要出现在 malilib 的热键总表里
                }
            });
            InputEventHandler.getKeybindManager().updateUsedKeys();
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 注册快捷键失败", t);
        }
    }

    /** 客户端配置热重载后同步键位。 */
    static void onConfigReloaded() {
        try {
            applyKey(StockpileConfigs.OPEN_KEY, ClientConfig.get().openKey);
            applyKey(StockpileConfigs.CONFIGS_KEY, ClientConfig.get().configsKey);
            applyKey(StockpileConfigs.REGION_KEY, ClientConfig.get().regionKey);
            applyKey(StockpileConfigs.HIGHLIGHT_KEY, ClientConfig.get().highlightKey);
            if (ClientConfig.get().highlightKey.isBlank()) WarehouseHighlight.clear();
            InputEventHandler.getKeybindManager().updateUsedKeys();
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 同步快捷键失败", t);
        }
    }

    /** 把 JSON 里手改的键位同步到面板持有的键位对象上。 */
    private static void applyKey(fi.dy.masa.malilib.config.options.ConfigHotkey hotkey, String desired) {
        if (hotkey == null || desired == null || desired.equals(hotkey.getStringValue())) {
            return;
        }
        try {
            hotkey.setValueFromString(desired);
            InputEventHandler.getKeybindManager().updateUsedKeys();
            MaterialStockpile.LOGGER.info("[备货板] 快捷键已改为 '{}'", hotkey.getKeybind().getKeysDisplayString());
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 无效的快捷键 '{}'", desired, t);
        }
    }

    static String displayKey() {
        return display(openPanel);
    }

    /** 给界面提示用：框选仓库那个键。 */
    public static String displayRegionKey() {
        return display(setRegion);
    }

    private static String display(IKeybind keybind) {
        if (keybind == null) {
            return "?";
        }
        String keys = keybind.getKeysDisplayString();
        return keys == null || keys.isBlank() ? "未绑定" : pretty(keys);
    }

    /** 把 MaLiLib 的键名换成玩家看得懂的中文（LEFT_SHIFT + C → 左Shift + C）。 */
    public static String pretty(String keys) {
        if (keys == null) {
            return "?";
        }
        return keys
                .replace("LEFT_SHIFT", "左Shift")
                .replace("RIGHT_SHIFT", "右Shift")
                .replace("LEFT_CONTROL", "Ctrl")
                .replace("RIGHT_CONTROL", "右Ctrl")
                .replace("LEFT_ALT", "Alt")
                .replace("RIGHT_ALT", "右Alt")
                .replace("LEFT_SUPER", "Win");
    }

    static void message(String text) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            minecraft.player.sendSystemMessage(Component.literal("§e[备货板] §r" + text));
        }
    }

    /** M+X：直接打开配置面板（和 Litematica 的配置页同款）。 */
    private static final class OpenConfigsCallback implements IHotkeyCallback {
        @Override
        public boolean onKeyAction(KeyAction action, IKeybind keybind) {
            if (action != KeyAction.PRESS) {
                return false;
            }
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player == null || minecraft.level == null) {
                return false;
            }
            GuiBase.openGui(new GuiStockpileConfigs(null));
            return true;
        }
    }

    private static final class OpenPanelCallback implements IHotkeyCallback {
        @Override
        public boolean onKeyAction(KeyAction action, IKeybind keybind) {
            if (action != KeyAction.PRESS) {
                return false;
            }
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player == null || minecraft.level == null) {
                return false;
            }
            GuiBase.openGui(new StockpileScreen());
            return true;
        }
    }

    /** 菜单和快捷键都使用当前任务最后选中的材料页。 */
    static String bindCurrentRegion() {
        var board = BoardCache.board();
        if (board.id.isBlank() || !board.id.equals(BoardCache.selectedId())) return "请先选中任务并等待同步。";
        boolean fill = BoardCache.fillPageSelected();
        if (board.locked(fill)) return "仓库已由 " + board.lockOwner(fill) + " 锁定，请先在备货板解锁。";
        if (!board.supportsRegions && fill) return "容器独立仓库需要服务端更新到 2.44.7。";
        String list = board.supportsRegions ? (fill ? ClientOps.LIST_FILL : ClientOps.LIST_BLOCK) : null;
        LitematicaBridge.Outcome outcome = LitematicaBridge.buildRegion(board.id, list);
        if (outcome.failed()) return outcome.message();
        if (!NetRoute.send(outcome.json())) return "未连接到备货服务端。";
        String label = board.supportsRegions ? (fill ? "容器仓库" : "建筑仓库") : "共享仓库";
        return "已提交" + label + "选区，等待服务端确认。";
    }

    /** 框选完直接按：把当前选区设成当前页的仓库。 */
    private static final class SetRegionCallback implements IHotkeyCallback {
        @Override
        public boolean onKeyAction(KeyAction action, IKeybind keybind) {
            if (action != KeyAction.PRESS) {
                return false;
            }
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player == null || minecraft.level == null) {
                return false;
            }

            message(bindCurrentRegion());
            return true;
        }
    }
}
