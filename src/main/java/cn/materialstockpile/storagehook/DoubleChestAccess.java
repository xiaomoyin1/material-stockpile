package cn.materialstockpile.storagehook;

import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(CompoundContainer.class)
public interface DoubleChestAccess {
    @Accessor("container1") Container materialstockpile$first();
    @Accessor("container2") Container materialstockpile$second();
}
