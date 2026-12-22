package cn.materialstockpile.net;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import net.minecraft.network.FriendlyByteBuf;

/** 按 UTF-8 字节分包。只在整份清单收齐后解码，绝不提交部分任务。 */
public final class MessageParts {
    public static final int PART_BYTES = 30000;
    // 限制单次未完成传输的内存占用，不依赖材料行数。
    public static final int REQUEST_BYTES = 8 * 1024 * 1024;
    public static final int BOARD_BYTES = 32 * 1024 * 1024;
    private static final AtomicInteger NEXT_ID = new AtomicInteger();

    private MessageParts() {}

    public record Part(int id, int offset, int total, byte[] data) {
        public void write(FriendlyByteBuf buf) {
            buf.writeInt(id);
            buf.writeInt(offset);
            buf.writeInt(total);
            buf.writeByteArray(data);
        }

        public static Part read(FriendlyByteBuf buf) {
            return new Part(buf.readInt(), buf.readInt(), buf.readInt(), buf.readByteArray(PART_BYTES));
        }
    }

    public static boolean send(String text, int limit, Consumer<Part> sink) {
        if (text == null || text.isEmpty() || text.length() > limit) return false;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > limit) return false;
        int id = NEXT_ID.incrementAndGet();
        for (int from = 0; from < bytes.length; from += PART_BYTES) {
            int end = Math.min(from + PART_BYTES, bytes.length);
            sink.accept(new Part(id, from, bytes.length, Arrays.copyOfRange(bytes, from, end)));
        }
        return true;
    }

    /** Minecraft 连接有序，每个发送者同一方向最多保留一份未收齐的消息。 */
    public static final class Receiver {
        private final int limit;
        private ByteArrayOutputStream buffer;
        private int id;
        private int total;
        private long updated;

        public Receiver(int limit) { this.limit = limit; }
        public void clear() { buffer = null; }
        public boolean pending() { return buffer != null; }
        public boolean expired(long now) { return pending() && now - updated > 30_000_000_000L; }

        public String accept(Part part, long now) {
            if (expired(now) || part.offset == 0) clear();
            if (part.total <= 0 || part.total > limit || part.offset < 0 || part.offset >= part.total
                    || part.data.length != Math.min(PART_BYTES, part.total - part.offset)) {
                clear();
                throw new IllegalArgumentException("无效的材料分包长度");
            }
            if (part.offset == 0) {
                // 不根据网络声明的总长度预分配。
                buffer = new ByteArrayOutputStream(part.data.length);
                id = part.id;
                total = part.total;
            }
            if (buffer == null || id != part.id || total != part.total || part.offset != buffer.size()) {
                clear();
                throw new IllegalArgumentException("材料分包不完整或顺序错误");
            }
            updated = now;
            buffer.writeBytes(part.data);
            if (buffer.size() < total) return null;
            String result = buffer.toString(StandardCharsets.UTF_8);
            clear();
            return result;
        }
    }
}
