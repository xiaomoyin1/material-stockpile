package cn.materialstockpile.util;

import java.util.Locale;

/**
 * 世界标识 -> 安全的文件名片段（本地模式每张存档 / 每个服务器各存一份）。
 *
 * <p>纯字符串处理，离线可测：中文、空格、路径分隔符都会被换成下划线，
 * 太长就截断并补一段哈希，避免撞名。
 */
public final class WorldKey {
    /** 截断长度上限，剩下的用哈希补。 */
    public static final int MAX_LENGTH = 48;

    private WorldKey() {
    }

    public static String sanitize(String key) {
        String source = key == null ? "" : key.trim();
        if (source.isEmpty()) {
            return "world";
        }
        String safe = source.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safe.length() <= MAX_LENGTH) {
            return safe;
        }
        return safe.substring(0, MAX_LENGTH) + "-" + Integer.toHexString(source.hashCode());
    }

    /** 单机存档用 {@code sp:存档名}，服务器用 {@code mp:地址}，其它情况一个兜底名。 */
    public static String describe(String levelName, String serverAddress) {
        if (levelName != null && !levelName.isBlank()) {
            return "sp:" + levelName.trim();
        }
        if (serverAddress != null && !serverAddress.isBlank()) {
            return "mp:" + serverAddress.trim().toLowerCase(Locale.ROOT);
        }
        return "world";
    }
}
