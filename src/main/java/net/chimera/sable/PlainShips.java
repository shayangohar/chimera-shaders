// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.chimera.render.TerrainBatches;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.minecraft.client.renderer.RenderType;
import net.vulkanmod.gl.GlFramebuffer;
import net.vulkanmod.render.chunk.buffer.AreaBuffer;
import net.vulkanmod.render.vertex.TerrainRenderType;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.Pipeline;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

/**
 * Draws ships' blocks without the pack, into whatever is bound, for mods that show a ship outside the level:
 * Simulated's contraption diagrams, and the shadow ships cast on its End sea.
 */
final class PlainShips {
    private static final TerrainBatches BATCH = TerrainBatches.ofSections(1);

    private PlainShips() {
    }

    /** Whether a mod is drawing outside the level, where neither the pack nor the level's view applies. */
    static boolean outsideLevel() {
        return !ChimeraEntityBridge.renderingLevel();
    }

    /** Draws one layer; the caller has set up {@code type}. */
    static void draw(Iterable<ClientSubLevel> ships, RenderType type, double cameraX, double cameraY, double cameraZ,
                     Matrix4f view, Matrix4f projection) {
        TerrainRenderType layer = TerrainRenderType.get(type);
        AreaBuffer vertices = Ships.BUILDS.pool().getDrawBuffers().getAreaBuffer(layer);
        if (vertices == null || Renderer.skipRendering || !Renderer.isRecording()) return;
        GraphicsPipeline pipeline = ChimeraTerrainPipelines.shipPipeline();
        Renderer renderer = Renderer.getInstance();
        Pipeline previous = renderer.getBoundPipeline();
        VRenderSystem.setPrimitiveTopologyGL(GL11.GL_TRIANGLES);
        layer.setCutoutUniform();
        try {
            GlFramebuffer.ensureDrawFramebufferRendering();
            ShipDrawer.bindTextures();
            renderer.bindGraphicsPipeline(pipeline);
            ShipDrawer.bind(vertices, layer);
            for (ClientSubLevel ship : ships) {
                if (!(ship.getRenderData() instanceof ShipRenderData data)) continue;
                Matrix4f turned = data.getTransformation(cameraX, cameraY, cameraZ).setTranslation(0, 0, 0);
                VRenderSystem.applyMVP(view.mul(turned, turned), projection);
                renderer.uploadAndBindUBOs(pipeline);
                draw(data, layer, pipeline, ship.renderPose().transformPositionInverse(
                        new Vector3d(cameraX, cameraY, cameraZ)));
            }
        } finally {
            VRenderSystem.setChunkOffset(0, 0, 0);
            VRenderSystem.applyMVP(RenderSystem.getModelViewMatrix(), RenderSystem.getProjectionMatrix());
            renderer.restoreGraphicsPipeline(previous);
        }
    }

    /** @param camera where the ship's blocks are stored */
    private static void draw(ShipRenderData ship, TerrainRenderType layer, GraphicsPipeline pipeline,
                             Vector3d camera) {
        for (ShipSection section : ship.sections()) {
            if (!section.isCompiled() || ShipDrawer.parameters(section, layer).chimera$empty()) continue;
            Vector3f offset = ShipPlacement.offset(section.xOffset, section.yOffset, section.zOffset, camera);
            VRenderSystem.setChunkOffset(offset.x, offset.y, offset.z);
            Renderer.getInstance().pushConstants(pipeline);
            ShipDrawer.parameters(section, layer).chimera$drawAs(BATCH, -1, 0);
            BATCH.submit();
        }
    }
}
