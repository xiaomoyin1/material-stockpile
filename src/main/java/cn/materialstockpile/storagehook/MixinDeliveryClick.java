package cn.materialstockpile.storagehook;

import cn.materialstockpile.server.WarehouseActions;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 只比较这一次服务端点击前后打开的仓库容器。漏斗、其他人和客户端预测不进此路径。 */
@Mixin(AbstractContainerMenu.class)
public abstract class MixinDeliveryClick {
    @Unique private WarehouseActions.Click materialstockpile$click;

    @Inject(method = "clicked", at = @At("HEAD"))
    private void materialstockpile$beforeDelivery(int slot, int button, ContainerInput action, Player player, CallbackInfo ci) {
        if (player instanceof ServerPlayer sp) {
            materialstockpile$click = WarehouseActions.before((AbstractContainerMenu)(Object)this, sp);
        }
    }

    @Inject(method = "clicked", at = @At("RETURN"))
    private void materialstockpile$afterDelivery(int slot, int button, ContainerInput action, Player player, CallbackInfo ci) {
        var click = materialstockpile$click;
        materialstockpile$click = null;
        if (click != null) click.finish();
    }
}
