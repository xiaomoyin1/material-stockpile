package cn.materialstockpile.server;

import cn.materialstockpile.MaterialStockpile;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;

/**
 * 服务端权限配置：{@code config/material_stockpile-server.json}。
 *
 * <p>公共服上玩家通常不是 OP，所以默认「谁都能设任务/框仓库」，
 * 腐竹如果怕被人乱改，把 {@code allowAllPlayersEdit} 改成 false，
 * 再把可信玩家的名字写进 {@code editors}。
 *
 * <p>文件改完保存即生效（约 2 秒内热重载），不用重启服务器。
 */
public final class ServerConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static ServerConfig instance = new ServerConfig();

    /** true：任何玩家都能改任务和仓库；false：只有 editors 里的人能改。 */
    public boolean allowAllPlayersEdit = true;

    /** 允许改板的玩家名（大小写不敏感）。 */
    public List<String> editors = new ArrayList<>();

    private static Path path;
    private static long lastModified = -1L;

    private ServerConfig() {
    }

    public static ServerConfig get() {
        return instance;
    }

    public static void reload() {
        Path file = file();
        if (file == null) {
            return;
        }
        path = file;
        if (!Files.isRegularFile(file)) {
            writeDefault(file);
            return;
        }
        try {
            lastModified = Files.getLastModifiedTime(file).toMillis();
            String json = Files.readString(file, StandardCharsets.UTF_8);
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                return;
            }
            JsonObject root = parsed.getAsJsonObject();
            ServerConfig fresh = new ServerConfig();
            if (root.has("allowAllPlayersEdit")) {
                fresh.allowAllPlayersEdit = root.get("allowAllPlayersEdit").getAsBoolean();
            }
            if (root.has("editors") && root.get("editors").isJsonArray()) {
                JsonArray names = root.getAsJsonArray("editors");
                for (JsonElement element : names) {
                    String name = element.getAsString();
                    if (!name.isBlank()) {
                        fresh.editors.add(name);
                    }
                }
            }
            instance = fresh;
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 读取服务端配置失败，沿用旧配置", t);
        }
    }

    /** 每 2 秒看一眼文件有没有被改过。 */
    public static void maybeReload() {
        Path file = path != null ? path : file();
        if (file == null) {
            return;
        }
        try {
            if (!Files.isRegularFile(file)) {
                return;
            }
            long modified = Files.getLastModifiedTime(file).toMillis();
            if (modified != lastModified) {
                reload();
                MaterialStockpile.LOGGER.info("[备货板] 服务端配置已热重载");
            }
        } catch (Throwable ignored) {
            // 文件正在被写的时候读不到，下次再说
        }
    }

    public static boolean canEdit(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        ServerConfig config = instance;
        if (config.allowAllPlayersEdit) {
            return true;
        }
        String name = player.getName().getString();
        for (String editor : config.editors) {
            if (editor.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    private static Path file() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve("material_stockpile-server.json");
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeDefault(Path file) {
        try {
            Files.createDirectories(file.getParent());
            JsonObject root = new JsonObject();
            root.addProperty("allowAllPlayersEdit", true);
            JsonArray editors = new JsonArray();
            editors.add("Steve");
            root.add("editors", editors);
            Files.writeString(file, GSON.toJson(root), StandardCharsets.UTF_8);
            MaterialStockpile.LOGGER.info("[备货板] 已生成服务端配置 {}", file);
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 写默认服务端配置失败", t);
        }
    }
}
