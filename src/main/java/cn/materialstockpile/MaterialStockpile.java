package cn.materialstockpile;

import cn.materialstockpile.net.Payloads;
import cn.materialstockpile.server.StockpileServer;
import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 投影备货板（material_stockpile）。
 *
 * <p>这个入口在客户端和服务端都会跑，但只做两件与「哪边」无关的事：
 * 注册报文类型、注册服务端逻辑（单机存档里的内置服务端同样受益）。
 * 任何碰到 Litematica / MaLiLib / 渲染的类都放在 client 包里，
 * 由 {@link MaterialStockpileClient} 单独初始化，保证服务端没有这些前置也能启动。
 */
public final class MaterialStockpile implements ModInitializer {
    public static final String MOD_ID = "material_stockpile";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        Payloads.registerCommon();
        StockpileServer.init();
        LOGGER.info("[备货板] 已加载");
    }
}
