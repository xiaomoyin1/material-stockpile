package cn.materialstockpile.client;

import cn.materialstockpile.MaterialStockpile;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

/**
 * 客户端偏好：{@code config/material_stockpile-client.json}。
 *
 * <p>改完保存即可生效（约 2 秒内热重载），不用重启游戏。
 */
public final class ClientConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static ClientConfig instance = new ClientConfig();
    private static Path path;
    private static long lastModified = -1L;

    /** HUD 总开关（GUI 里也能点）。 */
    public boolean hudEnabled = true;
    /** HUD 里是否画物品图标。 */
    public boolean hudShowIcons = true;
    /** HUD 里是否画总进度条。 */
    public boolean hudShowBar = true;
    /** HUD 里是否显示认领人名字。 */
    /** HUD 里是否把自己认领的材料排到最前面。 */
    public boolean hudClaimsFirst = true;
    /** HUD 是否只显示自己认领过的材料（默认开）。 */
    public boolean hudOnlyMyClaims = true;
    /** QuickCraft 的两个开关互相独立，均关闭时恢复两页团队收集。 */
    public boolean collectCurrentPage = true;
    public boolean collectOnlyMyClaims = true;
    public boolean completionNotice = true;
    /** 是否把玩家背包里带着的材料也算进「已收集」。 */
    public boolean countCarried = true;
    /** 是否把投影里容器的内容物（要塞进箱子的东西）也算进这份任务的备货需求。 */
    public boolean countContainerContents = true;
    /** 是否把投影里容器的内容物（要塞进箱子的东西）也算进材料需求。 */
    /** HUD 里缺口怎么显示：boxes（默认，按潜影盒）/ items（按个数）。 */
    public String hudCountMode = "boxes";
    /** 只显示还缺的项；关掉就显示全部（按缺口排序）。 */
    /** HUD 最多显示几行材料。 */
    public int hudRows = 8;
    /** HUD 缩放。 */
    public double hudScale = 1.0;
    /** HUD 贴哪个角：bottom_right（默认）/ bottom_left / top_left / top_right。 */
    public String hudAnchor = HudAnchor.DEFAULT;
    /** HUD 离屏幕边缘的水平距离（缩放前）。 */
    public int hudMarginX = 4;
    /** HUD 离屏幕边缘的垂直距离（缩放前）。 */
    public int hudMarginY = 4;
    /** 打开备货板界面的快捷键（MaLiLib 格式：逗号分隔键名，例如 M,C 或 LEFT_ALT+X）。 */
    public String openKey = "M,Z";
    /** 把当前 Litematica 选区设为仓库的快捷键。 */
    public String regionKey = "LEFT_SHIFT,C";
    /** 打开配置面板的快捷键。 */
    public String configsKey = "M,X";
    /** 默认留空。用户可在配置里绑定，或清空以停用。 */
    public String highlightKey = "";

    /**
     * 配置版本。1 / 缺省 = F9 + F8，2 = M+C 与 左Shift+C，3 = M+Z 与 左Shift+C。
     * 只在旧版本配置里把「还是老默认值」的键位换掉，玩家自己改过的键不动。
     */
    public static final int CONFIG_VERSION = 3;
    public int configVersion = CONFIG_VERSION;

    private ClientConfig() {
    }

    public static ClientConfig get() {
        return instance;
    }

    public static void load() {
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
            JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                return;
            }
            JsonObject root = parsed.getAsJsonObject();
            ClientConfig fresh = new ClientConfig();
            fresh.hudEnabled = bool(root, "hudEnabled", fresh.hudEnabled);
            fresh.hudShowIcons = bool(root, "hudShowIcons", fresh.hudShowIcons);
            fresh.hudShowBar = bool(root, "hudShowBar", fresh.hudShowBar);
            fresh.hudClaimsFirst = bool(root, "hudClaimsFirst", fresh.hudClaimsFirst);
            fresh.hudOnlyMyClaims = bool(root, "hudOnlyMyClaims", fresh.hudOnlyMyClaims);
            fresh.collectCurrentPage = bool(root, "collectCurrentPage", fresh.collectCurrentPage);
            fresh.collectOnlyMyClaims = bool(root, "collectOnlyMyClaims", fresh.collectOnlyMyClaims);
            fresh.completionNotice = bool(root, "completionNotice", fresh.completionNotice);
            fresh.countCarried = bool(root, "countCarried", fresh.countCarried);
            fresh.countContainerContents = bool(root, "countContainerContents", fresh.countContainerContents);
            fresh.hudCountMode = countMode(stringOr(root, "hudCountMode", fresh.hudCountMode));
            fresh.hudRows = Math.max(1, Math.min(40, intOr(root, "hudRows", fresh.hudRows)));
            fresh.hudScale = Math.max(0.5, Math.min(3.0, doubleOr(root, "hudScale", fresh.hudScale)));
            fresh.hudAnchor = HudAnchor.normalize(stringOr(root, "hudAnchor", fresh.hudAnchor));
            fresh.hudMarginX = Math.max(0, Math.min(400, intOr(root, "hudMarginX", fresh.hudMarginX)));
            fresh.hudMarginY = Math.max(0, Math.min(400, intOr(root, "hudMarginY", fresh.hudMarginY)));
            String key = stringOr(root, "openKey", fresh.openKey);
            if (!key.isBlank()) {
                fresh.openKey = key;
            }
            String regionKey = stringOr(root, "regionKey", fresh.regionKey);
            if (!regionKey.isBlank()) {
                fresh.regionKey = regionKey;
            }
            fresh.highlightKey = stringOr(root, "highlightKey", "").trim();
            String configsKey = stringOr(root, "configsKey", fresh.configsKey);
            if (!configsKey.isBlank()) {
                fresh.configsKey = configsKey;
            }

            // 旧配置里的默认键位升级到新默认；玩家自己改过的键不动。
            // 版本 3：打开面板 M+Z（更早是 M+C / F9），框选仓库 左Shift+C（更早是 F8）。
            boolean migrated = false;
            Integer version = root.has("configVersion") ? root.get("configVersion").getAsInt() : null;
            if (version == null || version < CONFIG_VERSION) {
                String newOpen = migrateKey(
                        migrateKey(fresh.openKey, "F9", "M,Z"),
                        "M,C", "M,Z");
                String newRegion = migrateKey(fresh.regionKey, "F8", "LEFT_SHIFT,C");
                migrated = !newOpen.equals(fresh.openKey) || !newRegion.equals(fresh.regionKey);
                fresh.openKey = newOpen;
                fresh.regionKey = newRegion;
                fresh.configVersion = CONFIG_VERSION;
            }
            instance = fresh;
            if (migrated) {
                MaterialStockpile.LOGGER.info("[备货板] 已把快捷键升级为 打开={} / 框选仓库={}",
                        fresh.openKey, fresh.regionKey);
                save();
            }
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 读取客户端配置失败，沿用旧配置", t);
        }
    }

    /**
     * 把「还是老默认值」的键位换成新默认值；玩家自定义过的原样返回。
     *
     * <p>单独抽出来是因为这里最容易写错，而且要能离线验证。
     */
    public static String migrateKey(String current, String oldDefault, String newDefault) {
        if (current == null || current.isBlank() || oldDefault.equalsIgnoreCase(current.trim())) {
            return newDefault;
        }
        return current;
    }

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
                load();
                Keybinds.onConfigReloaded();
            }
        } catch (Throwable ignored) {
            // 文件正在被写，下次再说
        }
    }

    public static void save() {
        Path file = path != null ? path : file();
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            JsonObject root = new JsonObject();
            ClientConfig config = instance;
            root.addProperty("hudEnabled", config.hudEnabled);
            root.addProperty("hudShowIcons", config.hudShowIcons);
            root.addProperty("hudShowBar", config.hudShowBar);
            root.addProperty("hudClaimsFirst", config.hudClaimsFirst);
            root.addProperty("hudOnlyMyClaims", config.hudOnlyMyClaims);
            root.addProperty("collectCurrentPage", config.collectCurrentPage);
            root.addProperty("collectOnlyMyClaims", config.collectOnlyMyClaims);
            root.addProperty("completionNotice", config.completionNotice);
            root.addProperty("countCarried", config.countCarried);
            root.addProperty("countContainerContents", config.countContainerContents);
            root.addProperty("hudCountMode", countMode(config.hudCountMode));
            root.addProperty("hudRows", config.hudRows);
            root.addProperty("hudScale", config.hudScale);
            root.addProperty("hudAnchor", HudAnchor.normalize(config.hudAnchor));
            root.addProperty("hudMarginX", config.hudMarginX);
            root.addProperty("hudMarginY", config.hudMarginY);
            root.addProperty("openKey", config.openKey);
            root.addProperty("regionKey", config.regionKey);
            root.addProperty("configsKey", config.configsKey);
            root.addProperty("highlightKey", config.highlightKey);
            root.addProperty("configVersion", CONFIG_VERSION);
            Files.writeString(file, GSON.toJson(root), StandardCharsets.UTF_8);
            lastModified = Files.getLastModifiedTime(file).toMillis();
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 保存客户端配置失败", t);
        }
    }

    /** 认不出来的显示模式退回 boxes。 */
    private static String countMode(String raw) {
        return "items".equalsIgnoreCase(raw == null ? "" : raw.trim()) ? "items" : "boxes";
    }
    private static Path file() {        try {
            return FabricLoader.getInstance().getConfigDir().resolve("material_stockpile-client.json");
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeDefault(Path file) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(new JsonObject()), StandardCharsets.UTF_8);
            save();
            MaterialStockpile.LOGGER.info("[备货板] 已生成客户端配置 {}", file);
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 写默认客户端配置失败", t);
        }
    }

    private static boolean bool(JsonObject root, String key, boolean fallback) {
        try {
            return root.has(key) ? root.get(key).getAsBoolean() : fallback;
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static int intOr(JsonObject root, String key, int fallback) {
        try {
            return root.has(key) ? root.get(key).getAsInt() : fallback;
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static double doubleOr(JsonObject root, String key, double fallback) {
        try {
            return root.has(key) ? root.get(key).getAsDouble() : fallback;
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static String stringOr(JsonObject root, String key, String fallback) {
        try {
            return root.has(key) ? root.get(key).getAsString() : fallback;
        } catch (Throwable t) {
            return fallback;
        }
    }
}
