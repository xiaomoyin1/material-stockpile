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
            check(runtime.getMetadata().getVersion().getFriendlyString().equals("2.45.1-mc." + args[0]),
                    "selected " + args[0] + " core");
            check(fabric.getAllMods().stream().filter(m -> m.getMetadata().getId().equals("material_stockpile_core")).count() == 1,
                    "exactly one active core");
            check(fabric.getModContainer("material_stockpile").isPresent(), "universal mod detected");
        }
        boolean legacy = args.length > 0 && args[0].startsWith("1.");
        Class<?> level = Class.forName(legacy ? "net.minecraft.class_1937" : "net.minecraft.world.level.Level", false, loader);
        verifyHandler(level, "materialstockpile$inventoryChanged");
        Class<?> slots = Class.forName(legacy ? "net.minecraft.class_1703" : "net.minecraft.world.inventory.AbstractContainerMenu", false, loader);
        verifyHandler(slots, "materialstockpile$beforeDelivery");
        verifyHandler(slots, "materialstockpile$afterDelivery");
        Class<?> doubleChest = Class.forName(legacy ? "net.minecraft.class_1258" : "net.minecraft.world.CompoundContainer", false, loader);
        verifyHandler(doubleChest, "materialstockpile$first");
        verifyHandler(doubleChest, "materialstockpile$second");
        Class<?> container = Class.forName(legacy ? "net.minecraft.class_1263" : "net.minecraft.world.Container", false, loader);
        Object left = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[]{container}, (p,m,a) -> null);
        Object right = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[]{container}, (p,m,a) -> null);
        Object pair = doubleChest.getConstructor(container,container).newInstance(left,right);
        Class<?> access = Class.forName("cn.materialstockpile.storagehook.DoubleChestAccess", false, loader);
        check(access.isInstance(pair) && access.getMethod("materialstockpile$first").invoke(pair)==left
                && access.getMethod("materialstockpile$second").invoke(pair)==right, "double chest access returns both physical halves");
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
                "{\"items\":[[\"minecraft:stone\",4,4]],\"fill\":[[\"minecraft:apple\",8,3,[[\"Alex\",5]]]]}");
        var withBag = board.getMethod("displayWithCarried", String.class, java.util.Map.class);
        Object row = ((java.util.List<?>)board.getField("fillRows").get(view)).get(0);
        check(!(boolean)row.getClass().getMethod("done").invoke(row)
                && (int)row.getClass().getMethod("missing").invoke(row) == 5, "3/8 stored stays unchecked with no carried items");
        check((double)board.getMethod("progress").invoke(view) == 1.0
                && (double)board.getMethod("fillProgress").invoke(view) == 0.375, "separate 100% / 37.5%");
        Object spectator = withBag.invoke(view, "Other", java.util.Map.of("minecraft:apple",1043));
        check((long)board.getMethod("fillTotalMissing").invoke(spectator) == 5L, "non-claimant with 1043 items sees only warehouse");
        Object full = withBag.invoke(view,"Alex", java.util.Map.of("minecraft:apple",5));
        Object combined = ((java.util.List<?>)board.getField("fillRows").get(full)).get(0);
        check((boolean)combined.getClass().getMethod("done").invoke(combined)
                && (int)combined.getClass().getMethod("stored").invoke(combined)==3
                && (int)combined.getClass().getMethod("carried").invoke(combined)==5
                && (double)board.getMethod("fillProgress").invoke(full)==1.0, "3 stored + 5 carried completes personal fill");
        Object less = withBag.invoke(view,"Alex",java.util.Map.of("minecraft:apple",4));
        check((long)board.getMethod("fillTotalMissing").invoke(less)==1L
                && (long)board.getMethod("fillTotalMissing").invoke(view)==5L, "removing one reopens deficit, warehouse stays unchanged");
        Object shared = board.getMethod("fromJson",String.class).invoke(null,
                "{\"items\":[[\"minecraft:stone\",4,1,[[\"Alex\",3]]]],\"fill\":[[\"minecraft:stone\",8,0,[[\"Alex\",8]]]]}");
        Object split = withBag.invoke(shared,"Alex",java.util.Map.of("minecraft:stone",5));
        check((long)board.getMethod("totalMissing").invoke(split)==0L
                && (long)board.getMethod("fillTotalMissing").invoke(split)==6L, "shared inventory only allocated once");
        Object divided = board.getMethod("fromJson",String.class).invoke(null,
                "{\"items\":[[\"minecraft:stone\",4,0,[[\"Other\",4]]]],\"fill\":[[\"minecraft:stone\",8,0,[[\"Alex\",2],[\"Other\",3]]]]}");
        Object mine = withBag.invoke(divided,"Alex",java.util.Map.of("minecraft:stone",1043));
        check((long)board.getMethod("totalMissing").invoke(mine)==4L
                && (long)board.getMethod("fillTotalMissing").invoke(mine)==6L, "only own claimed row up to the claimed share");
        Object released = board.getMethod("fromJson",String.class).invoke(null,
                "{\"items\":[[\"minecraft:stone\",4,0]],\"fill\":[[\"minecraft:stone\",8,0,[[\"Other\",3]]]]}");
        Object after = withBag.invoke(released,"Alex",java.util.Map.of("minecraft:stone",1043));
        check((long)board.getMethod("totalMissing").invoke(after)==4L
                && (long)board.getMethod("fillTotalMissing").invoke(after)==8L, "release stops counting unchanged inventory");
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
        var callback = Arrays.stream(renderer.getMethods()).filter(m -> m.getName().startsWith("onRenderWorldLast") && Arrays.stream(overlay.getDeclaredMethods()).anyMatch(n -> n.getName().equals(m.getName()))).findFirst().orElseThrow();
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
        Class<?> td = Class.forName("cn.materialstockpile.server.TaskData",true,loader);
        Object job = td.getMethod("fromJson",String.class).invoke(null,
                "{\"id\":\"regions\",\"required\":{\"minecraft:stone\":4},\"fillRequired\":{\"minecraft:stone\":8}}");
        var bind = td.getMethod("bindRegion",String.class,String.class,int[].class);
        var writeStock = td.getMethod("replaceStored",boolean.class,java.util.Map.class);
        var save = td.getMethod("toJson");
        var snapshot = td.getMethod("snapshot");
        String dimension = "minecraft:overworld";
        int[] buildBox = new int[]{0,60,0,2,61,2};
        int[] fillBox = new int[]{12,61,2,10,60,0};
        check(bind.invoke(job,"block",dimension,buildBox)==null && bind.invoke(job,"fill",dimension,fillBox)==null,
                "separate building and fill warehouse setup");
        job = td.getMethod("fromJson",String.class).invoke(null,save.invoke(job).toString());
        writeStock.invoke(job,false,java.util.Map.of("minecraft:stone",10));
        writeStock.invoke(job,true,java.util.Map.of("minecraft:stone",3));
        Object dual = board.getMethod("fromJson",String.class).invoke(null, board.getMethod("toJson").invoke(snapshot.invoke(job)));
        check((boolean)board.getMethod("separateRegions").invoke(dual) && board.getField("supportsRegions").getBoolean(dual)
                && (long)board.getMethod("totalMissing").invoke(dual)==0L
                && (long)board.getMethod("fillTotalMissing").invoke(dual)==5L, "two regions survive reload and 10/4 never fills 3/8");
        check(bind.invoke(job,"fill",dimension,new int[]{10,60,0,12,61,2})==null
                && (long)board.getMethod("fillTotalMissing").invoke(snapshot.invoke(job))==5L, "same normalized region keeps inventory");
        Object creditBoard = board.getMethod("fromJson",String.class).invoke(null,
                "{\"tracking\":true,\"items\":[[\"stone\",4,1,[[\"Alex\",4,1]]]],\"fill\":[[\"stone\",8,2,[[\"Alex\",2,2],[\"Steve\",6]]]]}");
        Class<?> contributions = Class.forName("cn.materialstockpile.client.ContributionScreen",false,loader);
        var aggregate = contributions.getMethod("summarize",board,int.class);
        var totals = (java.util.List<?>)aggregate.invoke(null,creditBoard,2);
        var alex = totals.get(0);
        var stat = alex.getClass();
        check(totals.size()==2 && (long)stat.getMethod("claimed").invoke(alex)==6L
                && (long)stat.getMethod("delivered").invoke(alex)==3L
                && (long)stat.getMethod("remaining").invoke(alex)==3L
                && (long)stat.getMethod("remaining").invoke(totals.get(1))==6L, "player contributions and remaining on two pages");
        var fillStats = (java.util.List<?>)aggregate.invoke(null,creditBoard,1);
        check((long)stat.getMethod("remaining").invoke(fillStats.get(0))==0L
                && (long)stat.getMethod("delivered").invoke(fillStats.get(0))==2L, "personal fill delivered 2 of 2");
        Object fillHighlight = regionClass.getConstructor(board,boolean.class).newInstance(dual,true);
        var checkTab = regionClass.getMethod("matches",board,String.class,boolean.class);
        check((boolean)contains.invoke(fillHighlight,11,60,0) && !(boolean)contains.invoke(fillHighlight,1,60,0)
                && (boolean)checkTab.invoke(fillHighlight,dual,dimension,true)
                && !(boolean)checkTab.invoke(fillHighlight,dual,dimension,false),"highlight uses only selected warehouse");
        Object guarded = td.getMethod("fromJson",String.class).invoke(null,save.invoke(job).toString());
        var bindLock = td.getMethod("bindAndLock",String.class,String.class,int[].class,java.util.UUID.class,String.class);
        var ownerId = java.util.UUID.randomUUID();
        int[] newBounds = {27,60,0,29,61,2};
        check(bindLock.invoke(guarded,"fill",dimension,newBounds,ownerId,"Alex")==null, "bind and lock container area");
        guarded = td.getMethod("fromJson",String.class).invoke(null,save.invoke(guarded).toString());
        Object lockView = board.getMethod("fromJson",String.class).invoke(null, board.getMethod("toJson").invoke(snapshot.invoke(guarded)));
        var locked = board.getMethod("locked",boolean.class);
        check((boolean)locked.invoke(lockView,true) && !(boolean)locked.invoke(lockView,false)
                && "Alex".equals(board.getMethod("lockOwner",boolean.class).invoke(lockView,true))
                && board.getField("supportsLocks").getBoolean(lockView), "independent locks persist through save and board");
        check(bind.invoke(guarded,"fill",dimension,fillBox)!=null
                && td.getMethod("clearRegion",String.class).invoke(guarded,"fill")!=null
                && td.getMethod("clearRegion",String.class).invoke(guarded,"block")==null, "locked page refuses move and unlink only on that page");
        Class<?> confirmation = Class.forName("cn.materialstockpile.client.StockpileScreen$RegionConfirmation",false,loader);
        var confirmationCtor = confirmation.getDeclaredConstructors()[0];
        confirmationCtor.setAccessible(true);
        long rev = board.getField("lockRevision").getLong(lockView);
        Object confirm = confirmationCtor.newInstance("regions",true,true,dimension,newBounds,rev,true,System.currentTimeMillis()+4000L);
        Object expired = confirmationCtor.newInstance("regions",true,true,dimension,newBounds,rev,true,0L);
        var valid = confirmation.getDeclaredMethod("valid",board,boolean.class);
        valid.setAccessible(true);
        check((boolean)valid.invoke(confirm,lockView,true) && !(boolean)valid.invoke(confirm,lockView,false)
                && !(boolean)valid.invoke(expired,lockView,true), "unlock confirmation expires and rejects wrong page");
        board.getField("lockRevision").setLong(lockView,rev+1);
        check(!(boolean)valid.invoke(confirm,lockView,true), "unlock confirmation rejects changed lock revision");
        String previous = save.invoke(job).toString();
        check(bind.invoke(job,"fill",dimension,new int[]{2,61,2,4,65,4})!=null && save.invoke(job).toString().equals(previous),
                "overlap rejected without losing either region");
        check(bind.invoke(job,"fill",dimension,buildBox)==null && !(boolean)board.getMethod("separateRegions").invoke(snapshot.invoke(job)),
                "same region returns to shared inventory");
        check(!(boolean)board.getField("supportsRegions").get(view) && !(boolean)board.getMethod("separateRegions").invoke(view),
                "legacy warehouse recognized");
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
