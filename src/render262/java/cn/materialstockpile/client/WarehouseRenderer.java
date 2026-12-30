package cn.materialstockpile.client;

import fi.dy.masa.malilib.interfaces.IRenderer;
import fi.dy.masa.malilib.render.RenderUtils;
import fi.dy.masa.malilib.util.data.Color4f;
import fi.dy.masa.malilib.render.MaLiLibPipelines;
import fi.dy.masa.malilib.render.RenderContext;

/** 使用 MaLiLib 的世界渲染时机。所有仓库容器共用一次线框绘制。 */
final class WarehouseRenderer implements IRenderer {
    private static final Color4f GOLD = new Color4f(1.0F, 0.78F, 0.12F, 0.95F);

    @Override
    public void onRenderWorldLast(
            com.mojang.blaze3d.pipeline.RenderTarget arg0,
            org.joml.Matrix4fc arg1,
            net.minecraft.client.renderer.state.level.CameraRenderState arg2,
            net.minecraft.client.renderer.culling.Frustum arg3,
            net.minecraft.client.renderer.RenderBuffers arg4,
            com.mojang.blaze3d.buffers.GpuBufferSlice arg5,
            org.joml.Vector4f arg6,
            net.minecraft.util.profiling.ProfilerFiller arg7) {
        var boxes = WarehouseHighlight.positions();
        if (boxes.isEmpty()) return;
        try (var context = new RenderContext(() -> "Stockpile containers", MaLiLibPipelines.DEBUG_LINES_MASA_SIMPLE_NO_DEPTH_NO_CULL, 0)) {
            var builder = context.getBuilder();
            for (var box : boxes) {
                if (arg3 != null && !arg3.isVisible(box.bounds())) continue;
                var pos = box.pos();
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
