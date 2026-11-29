package cn.materialstockpile.client;

import cn.materialstockpile.net.Payloads;

/**
 * 上行的统一出口：装了服务端版就走网络，没装就走本地的「迷你服务端」。
 *
 * <p>界面里的所有操作都只调这里，不直接碰 {@link Payloads}，
 * 这样两种模式共用一套 UI 代码，也不会出现「本地模式仍然去发报文」的分叉。
 */
public final class NetRoute {
    private NetRoute() {
    }

    /** @return 有没有成功处理（false = 既没有服务端也进不了本地模式） */
    public static boolean send(String json) {
        if (LocalHost.handle(json)) {
            return true;
        }
        return Payloads.sendToServer(json);
    }

    /** 当前是不是本地模式（没装服务端版，客户端自己算）。 */
    public static boolean local() {
        return LocalHost.active();
    }

    /** 本地模式下能不能真的读到仓库箱子（单机可以，别人的服务器只能数背包）。 */
    public static boolean localContainers() {
        return LocalHost.readsContainers();
    }
}
