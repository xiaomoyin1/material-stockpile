package cn.materialstockpile.client;

import fi.dy.masa.malilib.interfaces.IRenderer;
import fi.dy.masa.malilib.render.RenderUtils;
import fi.dy.masa.malilib.util.Color4f;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

/** 使用 MaLiLib 的世界渲染时机。所有仓库容器共用一次线框绘制。 */
final class WarehouseRenderer implements IRenderer {
    private static final Color4f GOLD = new Color4f(1.0F, 0.78F, 0.12F, 0.95F);

    @Override
    public void onRenderWorldLast(
            org.joml.Matrix4f view,
            org.joml.Matrix4f projection) {
        var boxes = WarehouseHighlight.positions();
        if (boxes.isEmpty()) return;
        try {
            RenderSystem.disableDepthTest();
            RenderSystem.depthMask(false);
            RenderSystem.lineWidth(2.0F);
            RenderSystem.setShader(net.minecraft.client.renderer.GameRenderer::getPositionColorShader);
            // 1.21 至 1.21.4 的四参数重载默认相机在世界原点。
            var camera = net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            var frustum = new net.minecraft.client.renderer.culling.Frustum(view, projection);
            frustum.prepare(camera.x, camera.y, camera.z);
            var builder = Tesselator.getInstance().begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION_COLOR);
            for (var box : boxes) {
                if (!frustum.isVisible(box.bounds())) continue;
                var pos = box.pos();
                RenderUtils.drawBlockBoundingBoxOutlinesBatchedLines(pos, camera, GOLD, 0.003, builder);
            }
            try (var mesh = builder.build()) {
                if (mesh != null) BufferUploader.drawWithShader(mesh);
            }
        } catch (Exception | LinkageError e) {
            WarehouseHighlight.drawFailed(e);
        } finally {
            RenderSystem.lineWidth(1.0F);
            RenderSystem.depthMask(true);
            RenderSystem.enableDepthTest();
        }
    }
}
