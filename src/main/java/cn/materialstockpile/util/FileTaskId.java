package cn.materialstockpile.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 把「原理图文件的相对路径」变成一个稳定的任务 id。
 *
 * <p>为什么需要稳定：同一份投影，不管是 A 建的还是 B 建的、今天还是明天建的，
 * 只要文件还是那个文件，就应该落到同一个任务上，而不是每点一次多出一份。
 *
 * <p>服务端只把 id 当不透明字符串（上限 64 字符），所以这里做两件事：
 * 统一路径分隔符 / 小写（Windows 文件系统不区分大小写），太长就换成 SHA-1 摘要。
 */
public final class FileTaskId {
    public static final String PREFIX = "file:";
    /** 服务端 TaskData 对 id 的长度上限。 */
    public static final int MAX_LENGTH = 64;

    private FileTaskId() {
    }

    /**
     * 由文件相对路径生成任务 id。
     *
     * @param relativePath 相对「原理图根目录」的路径，例如 {@code 城堡/主塔.litematic}
     */
    public static String of(String relativePath) {
        String normalized = normalize(relativePath);
        String candidate = PREFIX + normalized;
        if (candidate.length() <= MAX_LENGTH) {
            return candidate;
        }
        return PREFIX + sha1Hex(normalized);
    }

    /** 统一分隔符、去掉开头的 ./ 和 /、转小写。 */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.replace('\\', '/');
        while (value.startsWith("./")) {
            value = value.substring(2);
        }
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        return value.toLowerCase(Locale.ROOT);
    }

    /** 给界面显示用的「去掉扩展名的文件名」。 */
    public static String displayName(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static String sha1Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                builder.append(Character.forDigit((b >> 4) & 0xF, 16));
                builder.append(Character.forDigit(b & 0xF, 16));
            }
            return builder.toString();
        } catch (Throwable t) {
            // 理论上不会发生；真发生了就退回一个足够稳定的字符串
            return "hash" + Integer.toHexString(value.hashCode());
        }
    }
}
