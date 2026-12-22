package cn.materialstockpile.storagehook;

import cn.materialstockpile.server.StockpileScanner;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 玩家、漏斗及其他自动化设备调用 BlockEntity.setChanged 时只记录位置。 */
@Mixin(Level.class)
public abstract class MixinLevelInventory {
    @Inject(method = "blockEntityChanged", at = @At("HEAD"))
    private void materialstockpile$inventoryChanged(BlockPos pos, CallbackInfo ci) {
        if ((Object) this instanceof ServerLevel level) StockpileScanner.changed(level, pos);
    }
}
