package cn.materialstockpile.mixin;

import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Mixin 配置的开关。
 *
 * <p>本模组的服务端版本不需要 Litematica，客户端也可能没装它，
 * 所以这一整套「往 Litematica 界面里塞按钮」的 Mixin 只在
 * Litematica + MaLiLib 都在的时候才应用；少了任何一个就直接跳过，
 * 不会因为找不到目标类而让游戏起不来。
 */
public final class StockpileMixinPlugin implements IMixinConfigPlugin {
    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        try {
            FabricLoader loader = FabricLoader.getInstance();
            return loader.isModLoaded("litematica") && loader.isModLoaded("malilib");
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
