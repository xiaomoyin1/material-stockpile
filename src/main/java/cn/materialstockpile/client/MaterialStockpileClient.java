package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.net.Payloads;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;

/**
 * 客户端入口。
 *
 * <p>载入配置，注册报文接收、HUD、快捷键和仓库高亮。
 * 真正的数据都在服务端算好推下来，这里没有任何「以我为准」的逻辑。
 */
public final class MaterialStockpileClient implements ClientModInitializer {
    /** 每 200 tick（10 秒）只校验版本，丢包再补发完整清单。 */
    private static final int RESYNC_INTERVAL_TICKS = 200;

    private static int ticks;
    private static boolean wasInWorld;

    @Override
    public void onInitializeClient() {
        ClientConfig.load();
        // 配置面板与键位对象都从这份 JSON 灌值，顺序不能反
        try {
            StockpileConfigs.loadFrom(ClientConfig.get());
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 载入配置面板失败（键位用默认值）", t);
        }
        Payloads.registerClientReceiver();

        if (ModPresence.hud()) {
            StockpileHud.register();
        } else {
            MaterialStockpile.LOGGER.warn("[备货板] 缺少 fabric-rendering-v1 或 MaLiLib，HUD 不可用");
        }

        if (ModPresence.litematica()) {
            GuiStockpileConfigs.register();
            Keybinds.init();
            WarehouseHighlight.register();
            MaterialStockpile.LOGGER.info("[备货板] 客户端已加载，快捷键 {}", Keybinds.displayKey());
        } else {
            MaterialStockpile.LOGGER.warn("[备货板] 没检测到 Litematica/MaLiLib，"
                    + "投影取材料和界面都不可用（HUD 仍会显示服务端推来的数据）");
        }

        ClientTickEvents.END_CLIENT_TICK.register(MaterialStockpileClient::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> mc.execute(MaterialStockpileClient::disconnect));
    }

    private static void disconnect() {
        wasInWorld = false;
        BoardCache.clear();
        WarehouseHighlight.clear();
        CompletionNotice.clear();
    }

    private static void tick(Minecraft minecraft) {
        ticks++;

        if ((ticks % 40) == 0) {
            ClientConfig.maybeReload();
        }

        boolean inWorld = minecraft.player != null && minecraft.level != null;
        if (!inWorld) {
            if (wasInWorld) disconnect();
            return;
        }

        WarehouseHighlight.tick(minecraft);
        if (!wasInWorld) {
            wasInWorld = true;
            hello();
            return;
        }

        // 玩家背包有变化时快速更新。部分容器操作不会递增版本号，每半秒复核一次。
        if (ticks % 2 == 0) {
            BoardCache.refreshCarried(ticks % 10 == 0);
        }
        CompletionNotice.tick(minecraft);
        if ((ticks % RESYNC_INTERVAL_TICKS) == 0) {
            hello();
        }
    }

    private static void hello() {
        // 只向安装了本模组的服务端请求同步。
        NetRoute.send(BoardCache.hello());
    }
}
