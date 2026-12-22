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
        Class<?> level = Class.forName("net.minecraft.world.level.Level", false, loader);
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
        System.out.println("FABRIC MENU CHECK OK");
    }
}
