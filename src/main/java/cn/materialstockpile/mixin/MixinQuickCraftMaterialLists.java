package cn.materialstockpile.mixin;

import cn.materialstockpile.MaterialStockpile;
import cn.materialstockpile.client.QuickCraftBridge;
import java.util.List;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 让 QuickCraft 的「自动收集投影材料」也能吃到我们板子上的缺口。
 *
 * <p>QuickCraft 判断「有没有材料列表可收」和「要收什么」都走
 * {@code QuickLitematicaMaterialLists} 的两个静态方法，我们只在这两个方法的返回值上动手：
 * <ul>
 *   <li>{@code hasVisibleMaterialLists}：我们的 HUD 在显示时也算「有列表」，它才会接管右键扫描；</li>
 *   <li>{@code getVisibleMaterialRequests}：把缺口补进它的请求列表（它已有的同物品只补差额）。</li>
 * </ul>
 *
 * <p>用 {@code targets} 字符串指向目标类，所以编译期不需要 QuickCraft；
 * 整套 mixin 由 {@link StockpileQuickCraftMixinPlugin} 在未安装 QuickCraft 时关掉。
 */
@Mixin(targets = "com.yiyihehe.quickcraft.litematica.QuickLitematicaMaterialLists")
public final class MixinQuickCraftMaterialLists {
    private MixinQuickCraftMaterialLists() {
    }

    @Inject(method = "getVisibleMaterialRequests", at = @At("RETURN"))
    @SuppressWarnings("unchecked")
    private static void materialstockpile$addRequests(Player player,
                                                     CallbackInfoReturnable<List<Object>> callbackInfo) {
        try {
            List<Object> requests = callbackInfo.getReturnValue();
            QuickCraftBridge.addMissingRequests(requests);
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 向 QuickCraft 补充收集请求失败", t);
        }
    }

    @Inject(method = "hasVisibleMaterialLists", at = @At("RETURN"), cancellable = true)
    private static void materialstockpile$hudCountsAsVisible(Player player,
                                                             CallbackInfoReturnable<Boolean> callbackInfo) {
        try {
            if (!callbackInfo.getReturnValueZ() && QuickCraftBridge.hudVisible()) {
                callbackInfo.setReturnValue(true);
            }
        } catch (Throwable t) {
            MaterialStockpile.LOGGER.warn("[备货板] 判断 HUD 可见性失败", t);
        }
    }
}
