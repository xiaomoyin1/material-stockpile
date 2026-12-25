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

/** 小消息沿用现有 JSON 通道，超长清单和看板使用独立分包通道。 */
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

    public static final CustomPacketPayload.Type<TaskPart> TASK_PART =
            new CustomPacketPayload.Type<>(Identifier.parse(MaterialStockpile.MOD_ID + ":task_part"));
    public static final CustomPacketPayload.Type<ListPart> LIST_PART =
            new CustomPacketPayload.Type<>(Identifier.parse(MaterialStockpile.MOD_ID + ":list_part"));
    public static final CustomPacketPayload.Type<BoardPart> BOARD_PART =
            new CustomPacketPayload.Type<>(Identifier.parse(MaterialStockpile.MOD_ID + ":board_part"));

    public record TaskPart(MessageParts.Part part) implements CustomPacketPayload {
        @Override public Type<TaskPart> type() { return TASK_PART; }
    }

    public record ListPart(MessageParts.Part part) implements CustomPacketPayload {
        @Override public Type<ListPart> type() { return LIST_PART; }
    }

    public record BoardPart(MessageParts.Part part) implements CustomPacketPayload {
        @Override public Type<BoardPart> type() { return BOARD_PART; }
    }

    public static final StreamCodec<FriendlyByteBuf, TaskPart> TASK_PART_CODEC =
            StreamCodec.of((buf, msg) -> msg.part().write(buf), buf -> new TaskPart(MessageParts.Part.read(buf)));
    public static final StreamCodec<FriendlyByteBuf, ListPart> LIST_PART_CODEC =
            StreamCodec.of((buf, msg) -> msg.part().write(buf), buf -> new ListPart(MessageParts.Part.read(buf)));
    public static final StreamCodec<FriendlyByteBuf, BoardPart> BOARD_PART_CODEC =
            StreamCodec.of((buf, msg) -> msg.part().write(buf), buf -> new BoardPart(MessageParts.Part.read(buf)));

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
        PayloadTypeRegistry.serverboundPlay().register(TASK_PART, TASK_PART_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(LIST_PART, LIST_PART_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(BOARD_PART, BOARD_PART_CODEC);
    }

    /** 只允许在客户端主入口调用。 */
    public static void registerClientReceiver() {
        MessageParts.Receiver receiver = new MessageParts.Receiver(MessageParts.BOARD_BYTES);
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> client.execute(receiver::clear));
        ClientPlayNetworking.registerGlobalReceiver(S2C, (msg, context) -> context.client().execute(() -> {
            receiver.clear();
            cn.materialstockpile.client.BoardCache.acceptFromServer(msg.json());
        }));
        ClientPlayNetworking.registerGlobalReceiver(BOARD_PART, (msg, context) -> context.client().execute(() -> {
            try {
                String json = receiver.accept(msg.part(), System.nanoTime());
                if (json != null) cn.materialstockpile.client.BoardCache.acceptFromServer(json);
            } catch (IllegalArgumentException e) {
                MaterialStockpile.LOGGER.warn("[备货板] 未收到完整看板，等待下次同步", e);
            }
        }));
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
        if (!canTalkToServer() || json == null) return false;
        if (fitsRequest(json, MAX_JSON)) {
            ClientPlayNetworking.send(new ClientMessage(json));
            return true;
        }
        return ClientPlayNetworking.canSend(TASK_PART)
                && MessageParts.send(json, MessageParts.REQUEST_BYTES,
                        part -> ClientPlayNetworking.send(new TaskPart(part)));
    }

    /** 只给支持 list_part 的服务器发送大批次，旧版本自动拆为多条兼容请求。 */
    public static boolean sendList(String json) {
        if (!canTalkToServer()) return false;
        boolean modern = ClientPlayNetworking.canSend(LIST_PART);
        var messages = ListBatches.plan(json, modern);
        if (messages.isEmpty()) return false;
        for (String message : messages) {
            if (fitsRequest(message, MAX_JSON)) {
                ClientPlayNetworking.send(new ClientMessage(message));
            } else if (!modern || !MessageParts.send(message, MessageParts.REQUEST_BYTES,
                    part -> ClientPlayNetworking.send(new ListPart(part)))) {
                return false;
            }
        }
        return true;
    }

    public static void sendToPlayer(ServerPlayer player, BoardMessage message) {
        if (message.json().length() > MAX_BOARD_JSON) {
            if (!ServerPlayNetworking.canSend(player, BOARD_PART)) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c[备货板] 请更新客户端至 2.43.2 或更高版本以同步大清单。"));
            } else if (!MessageParts.send(message.json(), MessageParts.BOARD_BYTES,
                    part -> ServerPlayNetworking.send(player, new BoardPart(part)))) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c[备货板] 看板同步数据超过 32 MiB。"));
            }
            return;
        }
        if (ServerPlayNetworking.canSend(player, S2C)) {
            ServerPlayNetworking.send(player, message);
        }
    }

}
