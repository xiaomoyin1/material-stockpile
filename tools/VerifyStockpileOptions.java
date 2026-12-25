import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.launch.knot.Knot;
public final class VerifyStockpileOptions {
    public static void main(String[] args) throws Throwable {
        ClassLoader loader = new Knot(EnvType.CLIENT).init(new String[]{"--gameDir", "."});
        var out = System.out;
        boolean old = net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer("minecraft").orElseThrow().getMetadata().getVersion().getFriendlyString().startsWith("1.");
        Class.forName(old ? "net.minecraft.class_155" : "net.minecraft.SharedConstants",true,loader)
                .getMethod(old ? "method_36208" : "tryDetectVersion").invoke(null);
        Class.forName(old ? "net.minecraft.class_2966" : "net.minecraft.server.Bootstrap",true,loader)
                .getMethod(old ? "method_12851" : "bootStrap").invoke(null);
        Class<?> c = Class.forName("cn.materialstockpile.client.StockpileConfigs",true,loader);
        Object key = c.getField("HIGHLIGHT_KEY").get(null);
        var options = (java.util.List<?>)c.getField("HOTKEY_OPTIONS").get(null);
        var hud = (java.util.List<?>)c.getField("HUD_OPTIONS").get(null);
        if (!options.contains(key) || options.size()!=4 || hud.size()!=12) throw new AssertionError();
        Object value = key.getClass().getMethod("getStringValue").invoke(key);
        if (!"".equals(value)) throw new AssertionError("nonempty hotkey " + value);
        out.println("[PASS] MaLiLib 4 hotkeys, highlight unbound and 12 HUD settings");
        Class<?> hudClass = Class.forName("cn.materialstockpile.client.StockpileHud", true, loader);
        Class<?> cfg = Class.forName("cn.materialstockpile.client.ClientConfig", true, loader);
        Class<?> boardClass = Class.forName("cn.materialstockpile.net.Board", true, loader);
        Class<?> rowClass = Class.forName("cn.materialstockpile.net.Board$Row", true, loader);
        Object config = cfg.getMethod("get").invoke(null);
        Object instance = hudClass.getConstructor().newInstance();
        var prepare = hudClass.getDeclaredMethod("prepareRows", boardClass, String.class, cfg);
        var amount = hudClass.getDeclaredMethod("amountText", rowClass, int.class);
        prepare.setAccessible(true);
        amount.setAccessible(true);
        Object sample = boardClass.getMethod("fromJson", String.class).invoke(null,
                "{\"items\":[[\"minecraft:powder_snow_bucket\",12,3],[\"minecraft:lava_bucket\",27,0]],"
                + "\"fill\":[[\"minecraft:water_bucket\",70,6]]}");
        var rows = (java.util.List<?>)boardClass.getField("rows").get(sample);
        var fills = (java.util.List<?>)boardClass.getField("fillRows").get(sample);
        for (String mode : new String[]{"boxes","items"}) {
            cfg.getField("hudCountMode").set(config, mode);
            prepare.invoke(instance, sample, "Alex", config);
            for (Object row : java.util.List.of(rows.get(0), rows.get(1), fills.get(0))) {
                int n = (int)rowClass.getMethod("missing").invoke(row);
                Object text = amount.invoke(instance, row, n);
                if (!(n + " 桶").equals(text)) throw new AssertionError(mode + " " + text);
            }
            out.println("[PASS] HUD " + mode + " powder snow 9, lava 27 and water 64 in buckets");
        }
        cfg.getField("hudOnlyMyClaims").set(config, true);
        cfg.getField("hudRows").set(config, 8);
        cfg.getField("hudCountMode").set(config, "boxes");
        var sorted = hudClass.getDeclaredField("sortedFill");
        sorted.setAccessible(true);
        var getId = rowClass.getMethod("id");
        var missing = rowClass.getMethod("missing");
        String[] ids = {"dragon_head","end_portal_frame","heavy_core","light_blue_glazed_terracotta","light_blue_terracotta","mangrove_wood","piglin_head","prismarine_brick_slab","prismarine_brick_stairs","red_bed","red_concrete","sand","stone","torch","white_wool"};
        for (String id : new String[]{"dragon_head","heavy_core"}) {
            String target = "minecraft:" + id;
            int rank = id.equals("dragon_head") ? 0 : 2;
            for (int[] counts : new int[][]{{0,0},{1,0},{0,3},{1,2},{3,0},{1,10},{1,11},{0,12},{0,2},{0,0}}) {
                var json = new StringBuilder("{\"fill\":[");
                for (int i = 0; i < ids.length; i++) {
                    if (i > 0) json.append(',');
                    json.append("[\"minecraft:").append(ids[i]).append("\",12,")
                        .append(ids[i].equals(id) ? counts[0] : 0).append(",[[\"Alex\",12]]]");
                }
                Object stored = boardClass.getMethod("fromJson",String.class).invoke(null,json.append("]}").toString());
                Object view = boardClass.getMethod("displayWithCarried",java.util.Map.class)
                        .invoke(stored,java.util.Map.of(target,counts[1]));
                prepare.invoke(instance,view,"Alex",config);
                var ordered = (java.util.List<?>)sorted.get(instance);
                var detail = (java.util.List<?>)boardClass.getMethod("sortedFillDisplay").invoke(view);
                int expected = 12 - counts[0] - counts[1];
                if (expected > 0) {
                    if (ordered.size()!=15 || !target.equals(getId.invoke(ordered.get(rank)))
                            || (int)missing.invoke(ordered.get(rank))!=expected || !target.equals(getId.invoke(detail.get(rank)))
                            || !Integer.toString(expected).equals(amount.invoke(instance,ordered.get(rank),expected))) {
                        throw new AssertionError(target + " moved or wrong amount, expected " + expected);
                    }
                } else {
                    if (ordered.size()!=14 || !target.equals(getId.invoke(detail.get(14)))
                            || !(boolean)rowClass.getMethod("done").invoke(detail.get(14))) throw new AssertionError(target);
                    for (Object pending : ordered) if (target.equals(getId.invoke(pending))) throw new AssertionError(target);
                }
            }
            out.println("[PASS] 15 claims, 8 visible, stable " + id + " until complete, returns after removal");
        }
    }
}
