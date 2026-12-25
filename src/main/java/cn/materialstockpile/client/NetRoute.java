package cn.materialstockpile.client;

import cn.materialstockpile.net.Payloads;

/**
 * 上行的统一出口：只走服务端。
 *
 * <p>本模组要求服务端也安装（服务端负责清点箱子、存任务、校验认领），
 * 客户端不提供任何「本地模式」。
 */
public final class NetRoute {
    private NetRoute() {
    }

    /** 服务端装没装本模组（能不能发报文）。 */
    public static boolean serverAvailable() {
        return Payloads.canTalkToServer();
    }

    /** 建筑材料和填充物的认领、撤销、忽略均走此入口。 */
    public static boolean sendList(String json) {
        return Payloads.sendList(json);
    }

    /** @return 有没有发出去（false = 服务器没装 / 没连上） */
    public static boolean send(String json) {
        if (!Payloads.canTalkToServer()) {
            return false;
        }
        return Payloads.sendToServer(json);
    }
}