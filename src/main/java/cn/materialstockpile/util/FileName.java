package cn.materialstockpile.util;

import java.util.Locale;

/**
 * 从路径里取文件名，给界面显示用。
 *
 * <p>为什么不用 {@code Path.getFileName()}：玩家给的可能是 Windows 反斜杠、也可能带引号/空格，
 * 这里只做纯字符串处理，行为可预测、也能离线测。
 */
public final class FileName {
    private FileName() {
    }

    /** 取最后一段路径。空/null 返回空串；已经是纯文件名时原样返回。 */
    public static String fromPath(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim().replace('\\', '/');
        if (value.isEmpty()) {
            return "";
        }
        int slash = value.lastIndexOf('/');
        if (slash >= 0) {
            value = value.substring(slash + 1);
        }
        return value.trim();
    }

    /** 显示用：截断到太长之前的中间省略，例如 {@code a…z.litematic}。 */
    public static String shorten(String fileName, int maxLength) {
        if (fileName == null) {
            return "";
        }
        if (maxLength <= 0 || fileName.length() <= maxLength) {
            return fileName;
        }
        if (maxLength <= 3) {
            return fileName.substring(0, maxLength);
        }
        int keep = maxLength - 1;
        int head = keep / 2;
        int tail = keep - head;
        return fileName.substring(0, head) + "…" + fileName.substring(fileName.length() - tail);
    }

    /** 小写形式，用于比较「文件名是不是就是任务名」。 */
    public static boolean sameText(String first, String second) {
        if (first == null || second == null) {
            return false;
        }
        return first.trim().toLowerCase(Locale.ROOT).equals(second.trim().toLowerCase(Locale.ROOT));
    }
}
