import java.lang.reflect.Modifier;
import java.util.Arrays;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.launch.knot.Knot;

/** Load and transform selected client classes with Fabric without launching the game. */
public final class VerifyFabricMenu {
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        System.out.println("[PASS] " + label);
    }

    private static void verifyHandler(Class<?> target, String handler) {
        check(Arrays.stream(target.getDeclaredMethods()).anyMatch(m -> m.getName().contains(handler)),
                target.getSimpleName() + " -> " + handler);
    }

    public static void main(String[] args) throws Throwable {
        ClassLoader loader = new Knot(EnvType.CLIENT).init(new String[]{"--gameDir", "."});
        if (args.length > 0) {
            var fabric = net.fabricmc.loader.api.FabricLoader.getInstance();
            var runtime = fabric.getModContainer("material_stockpile_core").orElseThrow();
            check(runtime.getMetadata().getVersion().getFriendlyString().equals("2.44.4-mc." + args[0]),
                    "selected " + args[0] + " core");
            check(fabric.getAllMods().stream().filter(m -> m.getMetadata().getId().equals("material_stockpile_core")).count() == 1,
                    "exactly one active core");
            check(fabric.getModContainer("material_stockpile").isPresent(), "universal mod detected");
        }
        boolean legacy = args.length > 0 && args[0].startsWith("1.");
        Class<?> level = Class.forName(legacy ? "net.minecraft.class_1937" : "net.minecraft.world.level.Level", false, loader);
        verifyHandler(level, "materialstockpile$inventoryChanged");
        Class<?> guiBase = Class.forName("fi.dy.masa.malilib.gui.GuiBase", false, loader);
        Class<?> menu = Class.forName("fi.dy.masa.litematica.gui.GuiMainMenu", false, loader);
        Class<?> placement = Class.forName("fi.dy.masa.litematica.gui.GuiPlacementConfiguration", false, loader);
        check(guiBase.isAssignableFrom(menu), "Litematica main menu extends MaLiLib GuiBase");
        verifyHandler(guiBase, "materialstockpile$resetLayout");
        verifyHandler(guiBase, "materialstockpile$ensureButton");
        check(!Modifier.isAbstract(guiBase.getDeclaredMethod("getMaterialStockpileMenuWidgets").getModifiers()),
                "Menu widget list accessor transformed");
        verifyHandler(placement, "materialstockpile$addBoardButton");
        for (String name : new String[]{"StockpileScreen", "MultiplierScreen", "StockpileFileBrowserScreen", "StockpileHud"}) {
            Class<?> type = Class.forName("cn.materialstockpile.client." + name, false, loader);
            check(type.getDeclaredMethods().length > 0 && !Modifier.isAbstract(type.getModifiers()),
                    name + " linked through the Fabric class loader");
        }
        for (String name : new String[]{"MaterialStockpile","client.MaterialStockpileClient","client.LitematicaBridge",
                "net.Payloads","server.StockpileScanner","server.ContainerCounter","server.StockpileServer"}) {
            Class.forName("cn.materialstockpile." + name, false, loader).getDeclaredMethods();
        }
        Class<?> screen = Class.forName("cn.materialstockpile.client.StockpileScreen", false, loader);
        for (String name : legacy ? new String[]{"method_25402","method_25403","method_25406","method_25401"}
                : new String[]{"mouseClicked","mouseDragged","mouseReleased","mouseScrolled"}) {
            var input = Arrays.stream(screen.getDeclaredMethods()).filter(m -> m.getName().equals(name))
                    .findFirst().orElseThrow();
            check(guiBase.getMethod(name, input.getParameterTypes()).getReturnType() == boolean.class,
                    "overrides " + name);
        }
        Class<?> board = Class.forName("cn.materialstockpile.net.Board", true, loader);
        Object view = board.getMethod("fromJson", String.class).invoke(null,
                "{\"items\":[[\"minecraft:stone\",4,4]],\"fill\":[[\"minecraft:apple\",8,3]]}");
        var withBag = board.getMethod("displayWithCarried", java.util.Map.class);
        Object row = ((java.util.List<?>)board.getField("fillRows").get(view)).get(0);
        check(!(boolean)row.getClass().getMethod("done").invoke(row)
                && (int)row.getClass().getMethod("missing").invoke(row) == 5, "3/8 stored stays unchecked with no carried items");
        check((double)board.getMethod("progress").invoke(view) == 1.0
                && (double)board.getMethod("fillProgress").invoke(view) == 0.375, "separate 100% / 37.5%");
        Object full = withBag.invoke(view, java.util.Map.of("minecraft:apple",5));
        Object combined = ((java.util.List<?>)board.getField("fillRows").get(full)).get(0);
        check((boolean)combined.getClass().getMethod("done").invoke(combined)
                && (int)combined.getClass().getMethod("stored").invoke(combined)==3
                && (int)combined.getClass().getMethod("carried").invoke(combined)==5
                && (double)board.getMethod("fillProgress").invoke(full)==1.0, "3 stored + 5 carried completes personal fill");
        Object less = withBag.invoke(view,java.util.Map.of("minecraft:apple",4));
        check((long)board.getMethod("fillTotalMissing").invoke(less)==1L
                && (long)board.getMethod("fillTotalMissing").invoke(view)==5L, "removing one reopens deficit, warehouse stays unchanged");
        Object shared = board.getMethod("fromJson",String.class).invoke(null,
                "{\"items\":[[\"minecraft:stone\",4,1]],\"fill\":[[\"minecraft:stone\",8,0]]}");
        Object split = withBag.invoke(shared,java.util.Map.of("minecraft:stone",5));
        check((long)board.getMethod("totalMissing").invoke(split)==0L
                && (long)board.getMethod("fillTotalMissing").invoke(split)==6L, "shared inventory only allocated once");
        Class.forName("cn.materialstockpile.client.CarriedInventory",false,loader).getDeclaredMethods();
        Class<?> pages = Class.forName("cn.materialstockpile.util.ScrollBar$Pages", true, loader);
        Object page = pages.getConstructor().newInstance();
        var set = pages.getMethod("set",boolean.class,int.class,int.class);
        var get = pages.getMethod("get",boolean.class);
        set.invoke(page,false,42,100);
        set.invoke(page,true,460,460);
        check((int)get.invoke(page,false) == 42 && (int)get.invoke(page,true) == 460, "independent scroll offsets");
        Class<?> bar = Class.forName("cn.materialstockpile.util.ScrollBar",true,loader);
        var drag = bar.getMethod("scrollForDrag",int.class,int.class,int.class,int.class,int.class);
        set.invoke(page,true,drag.invoke(null,460,-75,200,50,460),460);
        check((int)get.invoke(page,true)==230 && (int)get.invoke(page,false)==42, "drag fill up halfway");
        set.invoke(page,true,drag.invoke(null,230,200,200,50,460),460);
        check((int)get.invoke(page,true)==460, "drag fill to end");
        for (int stored : new int[]{3,7,8,12,3}) {
            Object roundtrip = board.getMethod("fromJson", String.class).invoke(null,
                    "{\"fill\":[[\"minecraft:apple\",8,"+stored+",[[\"Alex\",5]]]]}");
            Object item = ((java.util.List<?>)board.getField("fillRows").get(roundtrip)).get(0);
            check((boolean)item.getClass().getMethod("done").invoke(item) == (stored >= 8),
                    "fill tick threshold " + stored + "/8");
        }
        Object mixed = board.getMethod("fromJson", String.class).invoke(null,
                "{\"multiplier\":3,\"items\":[[\"stone\",6,2],[\"wood\",6,6]],"
                + "\"fill\":[[\"stone\",3,0],[\"apple\",24,3],[\"dirt\",3,0]],\"fillIgnore\":[\"dirt\"]}");
        Object kinds = board.getMethod("kindCounts").invoke(mixed);
        check((int)kinds.getClass().getMethod("total").invoke(kinds) == 3
                && (int)kinds.getClass().getMethod("building").invoke(kinds) == 2
                && (int)kinds.getClass().getMethod("fill").invoke(kinds) == 2
                && (int)kinds.getClass().getMethod("shared").invoke(kinds) == 1,
                "3 unique kinds at 3x, 2 building + 2 fill with one shared");
        check((int)kinds.getClass().getMethod("missing").invoke(kinds) == 2,
                "missing kinds count excludes ignored or completed rows, no double count");
        Class<?> order = Class.forName("cn.materialstockpile.client.HudOrder", true, loader);
        var focus = order.getMethod("useFillProgress", boolean.class, boolean.class, boolean.class, kinds.getClass());
        check(!(boolean)focus.invoke(null, false, true, true, kinds)
                && (boolean)focus.invoke(null, true, true, true, kinds), "single HUD progress follows selected tab");
        check((boolean)focus.invoke(null, false, false, true, kinds)
                && !(boolean)focus.invoke(null, true, true, false, kinds), "only pending group takes HUD priority");
        Class<?> overlay = Class.forName("cn.materialstockpile.client.WarehouseRenderer",false,loader);
        Class<?> renderer = Class.forName("fi.dy.masa.malilib.interfaces.IRenderer",false,loader);
        var callback = Arrays.stream(renderer.getMethods()).filter(m -> m.getName().equals("onRenderWorldLast")).findFirst().orElseThrow();
        check(renderer.isAssignableFrom(overlay)
                && overlay.getDeclaredMethod(callback.getName(),callback.getParameterTypes()) != null, "world overlay callback");
        Class<?> hl = Class.forName("cn.materialstockpile.client.WarehouseHighlight",true,loader);
        var positions = hl.getDeclaredMethod("positions");
        positions.setAccessible(true);
        check(((java.util.List<?>)positions.invoke(null)).isEmpty(), "highlight off on startup");
        var regionClass = Class.forName("cn.materialstockpile.client.WarehouseHighlight$Region",true,loader);
        board.getField("id").set(view, "warehouse");
        board.getField("dim").set(view, "minecraft:overworld");
        board.getField("hasBox").set(view,true);
        board.getField("box").set(view,new int[]{-2,-1,-9,6,8,10});
        var region = regionClass.getConstructor(board).newInstance(view);
        var contains = regionClass.getMethod("contains",int.class,int.class,int.class);
        var matches = regionClass.getMethod("matches",board,String.class);
        check((boolean)contains.invoke(region,-2,8,10) && !(boolean)contains.invoke(region,7,8,10)
                && (boolean)matches.invoke(region,view,"minecraft:overworld")
                && !(boolean)matches.invoke(region,view,"minecraft:the_nether"), "warehouse bounds and dimension");
        var cfg = Class.forName("cn.materialstockpile.client.ClientConfig",true,loader);
        check("".equals(cfg.getField("highlightKey").get(cfg.getMethod("get").invoke(null))), "highlight key unbound");
        Class.forName("cn.materialstockpile.client.Keybinds",false,loader).getDeclaredMethods();
        StringBuilder longList = new StringBuilder("{\"items\":[");
        for (int i = 0; i < 124; i++) {
            if (i > 0) longList.append(',');
            longList.append("[\"example:item_").append(i).append("\",3,0]");
        }
        Object large = board.getMethod("fromJson",String.class).invoke(null,longList.append("]}").toString());
        Object rows = board.getMethod("missingRows",boolean.class,java.util.List.class)
                .invoke(large,false,board.getMethod("sortedForDisplay").invoke(large));
        Class<?> planner = Class.forName("cn.materialstockpile.util.ClaimPlanner",true,loader);
        var plan = (java.util.Map<?,?>)planner.getMethod("planFillMissing",java.util.List.class,String.class)
                .invoke(null,rows,"Alex");
        check(plan.size() == 124 && plan.containsKey("example:item_123"), "includes last row after 64");
        System.out.println("FABRIC MENU CHECK OK");
    }
}
