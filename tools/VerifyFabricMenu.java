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
            check(runtime.getMetadata().getVersion().getFriendlyString().equals("2.44.0-mc." + args[0]),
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
        view = board.getMethod("displayWithCarried", java.util.Map.class).invoke(view, java.util.Map.of("minecraft:apple",5));
        Object row = ((java.util.List<?>)board.getField("fillRows").get(view)).get(0);
        check(!(boolean)row.getClass().getMethod("done").invoke(row)
                && (int)row.getClass().getMethod("missing").invoke(row) == 5, "3/8 stays unchecked with five carried");
        check((double)board.getMethod("progress").invoke(view) == 1.0
                && (double)board.getMethod("fillProgress").invoke(view) == 0.375, "separate 100% / 37.5%");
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
        System.out.println("FABRIC MENU CHECK OK");
    }
}
