package cn.materialstockpile.util;

import cn.materialstockpile.net.Board;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 把「谁认领了多少」渲染成人能读的文字。
 *
 * <p>纯字符串处理，不碰 Minecraft 类型（{@link Board.Claim} 也只是个 record），
 * 所以离线校验可以把各种截断情况都跑一遍。
 */
public final class ClaimText {
    /** 多个认领人之间的分隔符。 */
    private static final String SEPARATOR = " · ";

    private ClaimText() {
    }

    /**
     * 一行简洁版：{@code Steve 2,000 · Alex 1,000}，超过 {@code maxEntries} 人就用「等N人」收尾。
     *
     * @param claims     认领列表，null / 空返回空字符串
     * @param maxEntries 最多列几个人
     */
    public static String inline(List<Board.Claim> claims, int maxEntries) {
        return inline(claims, maxEntries, "");
    }

    public static String inline(List<Board.Claim> claims, int maxEntries, String itemId) {
        if (claims == null || claims.isEmpty()) {
            return "";
        }
        int limit = Math.max(1, maxEntries);
        StringBuilder builder = new StringBuilder();
        int shown = 0;
        for (Board.Claim claim : claims) {
            if (shown >= limit) {
                break;
            }
            if (shown > 0) {
                builder.append(SEPARATOR);
            }
            builder.append(claim.player()).append(' ').append(MaterialAmounts.count(itemId, claim.amount()));
            shown++;
        }
        if (claims.size() > shown) {
            builder.append(" 等").append(claims.size()).append("人");
        }
        return builder.toString();
    }

    /**
     * 只看自己的那一条认领，给 HUD 用：{@code 我 2,000}；自己没认领就返回空串。
     *
     * <p>HUD 上不显示别人的名字——那些留给备货板界面看。
     */
    public static String self(List<Board.Claim> claims, String playerName) {
        if (claims == null || claims.isEmpty() || playerName == null || playerName.isBlank()) {
            return "";
        }
        for (Board.Claim claim : claims) {
            if (playerName.equals(claim.player())) {
                return "我 " + count(claim.amount());
            }
        }
        return "";
    }

    /** 悬停提示用的逐行明细，每行一个认领人。 */
    public static List<String> lines(List<Board.Claim> claims) {
        return lines(claims, "");
    }

    public static List<String> lines(List<Board.Claim> claims, String itemId) {
        List<String> out = new ArrayList<>();
        if (claims == null) {
            return out;
        }
        for (Board.Claim claim : claims) {
            String line = "· " + claim.player() + " 认领 " + MaterialAmounts.count(itemId, claim.amount());
            if (claim.delivered() > 0) line += "　已交 " + MaterialAmounts.count(itemId, claim.delivered())
                    + "　待交 " + MaterialAmounts.count(itemId, claim.remaining());
            out.add(line);
        }
        return out;
    }

    public static int total(List<Board.Claim> claims) {
        if (claims == null) {
            return 0;
        }
        int sum = 0;
        for (Board.Claim claim : claims) {
            sum += claim.amount();
        }
        return sum;
    }

    /** 1,234 这种带千分位的数字。 */
    public static String count(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }
}
