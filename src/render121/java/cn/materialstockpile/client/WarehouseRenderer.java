package cn.materialstockpile.client;

import fi.dy.masa.malilib.interfaces.IRenderer;
import fi.dy.masa.malilib.render.RenderUtils;
import fi.dy.masa.malilib.util.data.Color4f;
import net.minecraft.core.BlockPos;
import fi.dy.masa.malilib.render.MaLiLibPipelines;
import fi.dy.masa.malilib.render.RenderContext;

/** 使用 MaLiLib 的世界渲染时机。所有仓库容器共用一次线框绘制。 */
final class WarehouseRenderer implements IRenderer {
    private static final Color4f GOLD = new Color4f(1.0F, 0.78F, 0.12F, 0.95F);

    @Override
    public void onRenderWorldLast(
            org.joml.Matrix4f arg0,
            org.joml.Matrix4f arg1) {
        var boxes = WarehouseHighlight.positions();
        if (boxes.isEmpty()) return;
        try (var context = new RenderContext(() -> "Stockpile containers", MaLiLibPipelines.DEBUG_LINES_MASA_SIMPLE_NO_DEPTH_NO_CULL)) {
            var builder = context.getBuilder();
            for (BlockPos pos : boxes) {
                RenderUtils.drawBlockBoundingBoxOutlinesBatchedLinesSimple(pos, GOLD, 0.003, 2.0F, builder);
            }
            try (var mesh = builder.build()) {
                if (mesh != null) context.draw(mesh, false, true);
            }
        } catch (Exception | LinkageError e) {
            WarehouseHighlight.drawFailed(e);
        }
    }
}
