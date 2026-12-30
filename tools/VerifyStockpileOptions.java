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
        if (!options.contains(key) || options.size()!=4 || hud.size()!=15) throw new AssertionError();
        Object value = key.getClass().getMethod("getStringValue").invoke(key);
        if (!"".equals(value)) throw new AssertionError("nonempty hotkey " + value);
        out.println("[PASS] MaLiLib 4 hotkeys, highlight unbound and 15 HUD settings");
        Class<?> hudClass = Class.forName("cn.materialstockpile.client.StockpileHud", true, loader);
        Class<?> cfg = Class.forName("cn.materialstockpile.client.ClientConfig", true, loader);
        Class<?> boardClass = Class.forName("cn.materialstockpile.net.Board", true, loader);
        Class<?> rowClass = Class.forName("cn.materialstockpile.net.Board$Row", true, loader);
        Object config = cfg.getMethod("get").invoke(null);
        for (String[] pair : new String[][]{{"COLLECT_CURRENT_PAGE", "collectCurrentPage"},
                {"COLLECT_ONLY_MY_CLAIMS", "collectOnlyMyClaims"}, {"COMPLETION_NOTICE", "completionNotice"}}) {
            Object option = c.getField(pair[0]).get(null);
            var field = cfg.getField(pair[1]);
            if (!hud.contains(option) || !field.getBoolean(config)) throw new AssertionError(pair[1]);
            for (boolean state : new boolean[]{false, true}) {
                field.setBoolean(config, state);
                c.getMethod("loadFrom", cfg).invoke(null, config);
                field.setBoolean(config, !state);
                c.getMethod("applyTo", cfg).invoke(null, config);
                if (field.getBoolean(config) != state) throw new AssertionError("roundtrip " + pair[1]);
            }
        }
        out.println("[PASS] independent collection filters and completion notice default on, roundtrip");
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
        Object split = boardClass.getMethod("fromJson", String.class).invoke(null,
                "{\"items\":[[\"minecraft:stone\",8,0,[[\"Alex\",2],[\"Steve\",6]]]],"
                + "\"fill\":[[\"minecraft:apple\",8,0,[[\"Alex\",2],[\"Steve\",6]]]]}");
        var buildRows = hudClass.getDeclaredField("sortedRows");
        buildRows.setAccessible(true);
        for (int carried : new int[]{0,1,2,1043}) {
            Object view = boardClass.getMethod("displayWithCarried",String.class,java.util.Map.class)
                    .invoke(split,"Alex",java.util.Map.of("minecraft:stone",carried,"minecraft:apple",carried));
            prepare.invoke(instance,view,"Alex",config);
            int left = Math.max(0, 2 - carried);
            for (var field : java.util.List.of(buildRows, sorted)) {
                var pending = (java.util.List<?>)field.get(instance);
                if (left==0 ? !pending.isEmpty() : pending.size()!=1 || (int)missing.invoke(pending.get(0))!=left)
                    throw new AssertionError("own share " + left + " vs " + pending);
            }
            cfg.getField("hudOnlyMyClaims").set(config,false);
            prepare.invoke(instance,view,"Alex",config);
            if ((int)missing.invoke(((java.util.List<?>)sorted.get(instance)).get(0)) != 6+left)
                throw new AssertionError("whole board lost teammate share");
            cfg.getField("hudOnlyMyClaims").set(config,true);
        }
        out.println("[PASS] own HUD counts only my 2 of 8 on both pages, full view keeps teammate deficit");
        var parse = boardClass.getMethod("fromJson",String.class);
        var carry = boardClass.getMethod("displayWithCarried",String.class,java.util.Map.class);
        var allReady = hudClass.getDeclaredField("allReady");
        var readyText = hudClass.getDeclaredField("readyText");
        var buildingTotals = hudClass.getDeclaredField("buildingTotals");
        var fillTotals = hudClass.getDeclaredField("fillTotals");
        for (var field : java.util.List.of(allReady, readyText, buildingTotals, fillTotals)) field.setAccessible(true);
        var collect = Class.forName("cn.materialstockpile.util.CollectDemand",true,loader)
                .getMethod("collectTargets",boardClass,String.class,boolean.class,boolean.class,boolean.class);
        String stoneId = "minecraft:stone";
        Object delivered = parse.invoke(null, """
                {"id":"a","hasBox":true,"items":[],
                 "fill":[["minecraft:stone",8,2,[["Alex",2,2],["Steve",6,0]]]]}
                """);
        prepare.invoke(instance,delivered,"Alex",config);
        if (!((java.util.List<?>)sorted.get(instance)).isEmpty() || allReady.getBoolean(instance)
                || !readyText.get(instance).toString().contains("已交付")
                || !collect.invoke(null,delivered,"Alex",true,true,true).equals(java.util.Map.of()))
            throw new AssertionError("Alex already delivered");
        prepare.invoke(instance,delivered,"Steve",config);
        if ((int)missing.invoke(((java.util.List<?>)sorted.get(instance)).get(0)) != 6
                || !collect.invoke(null,delivered,"Steve",true,true,true).equals(java.util.Map.of(stoneId,6)))
            throw new AssertionError("Steve still needs 6");
        out.println("[PASS] delivery of 2 ends personal HUD and collection without removing teammate 6");
        cfg.getField("hudCountMode").set(config, "items");
        cfg.getField("hudOnlyMyClaims").set(config, false);
        Object mixed = parse.invoke(null, """
                {"id":"a","hasBox":true,"items":[["minecraft:stone",2,0,[["Alex",2]]]],
                 "fill":[["minecraft:stone",6,0,[["Alex",3],["Steve",3]]],["minecraft:apple",10,0]],
                 "fillIgnore":["minecraft:apple"]}
                """);
        prepare.invoke(instance,mixed,"Alex",config);
        var amountLeft = buildingTotals.get(instance).getClass().getMethod("missing");
        if (!"2".equals(amountLeft.invoke(buildingTotals.get(instance))) || !"6".equals(amountLeft.invoke(fillTotals.get(instance))))
            throw new AssertionError("per-page totals");
        for (boolean onlyMine : new boolean[]{false,true}) {
            int fillGoal = onlyMine ? 3 : 6;
            if (!collect.invoke(null,mixed,"Alex",false,true,onlyMine).equals(java.util.Map.of(stoneId,2))
                    || !collect.invoke(null,mixed,"Alex",true,true,onlyMine).equals(java.util.Map.of(stoneId,fillGoal))
                    || !collect.invoke(null,mixed,"Alex",true,false,onlyMine).equals(java.util.Map.of(stoneId,2+fillGoal)))
                throw new AssertionError("collection scopes " + onlyMine);
            Object carrying = carry.invoke(mixed,"Alex",java.util.Map.of(stoneId,2));
            if (!collect.invoke(null,carrying,"Alex",true,true,onlyMine).equals(java.util.Map.of(stoneId,2+fillGoal))
                    || !collect.invoke(null,carrying,"Alex",false,true,onlyMine).equals(java.util.Map.of()))
                throw new AssertionError("overlap reserved once " + onlyMine);
        }
        if (!collect.invoke(null,mixed,"Pat",false,false,true).equals(java.util.Map.of()))
            throw new AssertionError("non-claimant collection");
        out.println("[PASS] HUD building 2 vs fill 6, four collection modes and reserved inventory");
        String full = """
                {"id":"a","hasBox":true,"items":[["minecraft:stone",4,4]],
                 "fill":[["minecraft:apple",8,8,[["Alex",8]]]],
                 "fillRegion":{"hasBox":true,"dim":"overworld","box":[1,1,1,2,2,2],"loaded":true,"scan":100}}
                """;
        Object stocked = parse.invoke(null,full);
        Object stale = parse.invoke(null,full.replace("\"loaded\":true","\"loaded\":false"));
        Object scanning = parse.invoke(null,full.replace("\"scan\":100","\"scan\":83"));
        Object ignored = parse.invoke(null,full.replace("\"loaded\":true","\"loaded\":false")
                .replace("\"fillRegion\"", "\"fillIgnore\":[\"minecraft:apple\"],\"fillRegion\""));
        Object packed = carry.invoke(parse.invoke(null,full.replace(",8,8,",",8,0,")),"Alex",java.util.Map.of("minecraft:apple",8));
        for (Object current : java.util.List.of(stocked, stale, scanning, ignored, packed)) {
            prepare.invoke(instance,current,"Alex",config);
            if (allReady.getBoolean(instance) != (current == stocked || current == ignored))
                throw new AssertionError("warehouse verification " + readyText.get(instance));
            if (current == packed && !readyText.get(instance).toString().contains("随身已备齐"))
                throw new AssertionError("inventory alone");
        }
        Class<?> notice = Class.forName("cn.materialstockpile.client.CompletionNotice",true,loader);
        var update = notice.getDeclaredMethod("update",boardClass);
        update.setAccessible(true);
        for (Object current : java.util.List.of(stocked, mixed, stale, scanning, packed)) {
            if ((boolean)update.invoke(null,current)) throw new AssertionError("early notice");
        }
        if (!(boolean)update.invoke(null,stocked) || (boolean)update.invoke(null,stocked)
                || (boolean)update.invoke(null,parse.invoke(null,full))) throw new AssertionError("repeat notice");
        update.invoke(null,mixed);
        if ((boolean)update.invoke(null,parse.invoke(null,full.replace("\"a\"","\"b\""))))
            throw new AssertionError("notice on task change");
        update.invoke(null,mixed);
        notice.getMethod("clear").invoke(null);
        if ((boolean)update.invoke(null,stocked)) throw new AssertionError("notice on reconnect");
        out.println("[PASS] stale, scanning, ignored and carried stock; one verified completion notice");
        cfg.getField("hudOnlyMyClaims").set(config, true);
        cfg.getField("hudCountMode").set(config, "boxes");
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
                Object view = boardClass.getMethod("displayWithCarried",String.class,java.util.Map.class)
                        .invoke(stored,"Alex",java.util.Map.of(target,counts[1]));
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
