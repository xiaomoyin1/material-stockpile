package cn.materialstockpile.net;

import cn.materialstockpile.MaterialStockpile;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;

/**
 * 双端报文。
 *
 * <p>只开两个通道：客户端上行 {@link ClientMessage}、服务端下行 {@link BoardMessage}，
 * 内容都是一个小 JSON 字符串。这样：
 * <ul>
 *   <li>配速快、字段可加，不用为每个动作定义一个码器；</li>
 *   <li>服务端 / 客户端 / 存档三处共用同一套序列化代码，不会漂移。</li>
 * </ul>
 *
 * <p>上行按实际 UTF-8 字节数检查，下行单独设置更大的长度限制。不切断 JSON。
 */
public final class Payloads {
    /** 客户端 -> 服务端。 */
    public static final CustomPacketPayload.Type<ClientMessage> C2S =
            new CustomPacketPayload.Type<>(Identifier.parse(MaterialStockpile.MOD_ID + ":client"));

    /** 服务端 -> 客户端。 */
    public static final CustomPacketPayload.Type<BoardMessage> S2C =
            new CustomPacketPayload.Type<>(Identifier.parse(MaterialStockpile.MOD_ID + ":board"));

    /** 单条报文允许的最大 JSON 长度，留一点余量给 writeUtf 的 32767 上限。 */
    public static final int MAX_JSON = 32000;
    // 下行上限为 1 MiB，按一个 Java 字符最多占用三个 UTF-8 字节预留。
    public static final int MAX_BOARD_JSON = 320000;

    public static boolean fitsRequest(String json, int budget) {
        int limit = Math.min(budget, MAX_JSON);
        return json != null && json.length() <= limit
                && json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= limit;
    }

    /** 上行编码器。离线校验会直接拿它做一次编解码往返。 */
    public static final StreamCodec<FriendlyByteBuf, ClientMessage> C2S_CODEC = StreamCodec.of(
            (FriendlyByteBuf buf, ClientMessage msg) -> buf.writeUtf(msg.json(), MAX_JSON),
            (FriendlyByteBuf buf) -> new ClientMessage(buf.readUtf(MAX_JSON)));

    /** 下行编码器。 */
    public static final StreamCodec<FriendlyByteBuf, BoardMessage> S2C_CODEC = StreamCodec.of(
            (FriendlyByteBuf buf, BoardMessage msg) -> buf.writeUtf(msg.json(), MAX_BOARD_JSON),
            (FriendlyByteBuf buf) -> new BoardMessage(buf.readUtf(MAX_BOARD_JSON)));

    private Payloads() {
    }

    public record ClientMessage(String json) implements CustomPacketPayload {
        @Override
        public CustomPacketPayload.Type<ClientMessage> type() {
            return C2S;
        }
    }

    public record BoardMessage(String json) implements CustomPacketPayload {
        @Override
        public CustomPacketPayload.Type<BoardMessage> type() {
            return S2C;
        }
    }

    /** 在两端的主入口调用：编码器必须双方都注册，否则收到的包会被当成未知通道丢掉。 */
    public static void registerCommon() {
        PayloadTypeRegistry.serverboundPlay().register(C2S, C2S_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(S2C, S2C_CODEC);
    }

    /** 只允许在客户端主入口调用。 */
    public static void registerClientReceiver() {
        ClientPlayNetworking.registerGlobalReceiver(S2C, (msg, context) ->
                context.client().execute(() -> cn.materialstockpile.client.BoardCache.acceptFromServer(msg.json())));
    }

    /** 客户端能否和当前服务器通信（服务端没装本模组时是 false）。 */
    public static boolean canTalkToServer() {
        try {
            return ClientPlayNetworking.canSend(C2S);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 客户端上行一条消息；服务端没装本模组时返回 false，调用方自己提示玩家。 */
    public static boolean sendToServer(String json) {
        if (!canTalkToServer() || !fitsRequest(json, MAX_JSON)) {
            return false;
        }
        ClientPlayNetworking.send(new ClientMessage(json));
        return true;
    }

    public static void sendToPlayer(ServerPlayer player, BoardMessage message) {
        if (message.json().length() > MAX_BOARD_JSON) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c[备货板] 任务数据过大，无法同步，请拆分任务。"));
            return;
        }
        if (ServerPlayNetworking.canSend(player, S2C)) {
            ServerPlayNetworking.send(player, message);
        }
    }

}
