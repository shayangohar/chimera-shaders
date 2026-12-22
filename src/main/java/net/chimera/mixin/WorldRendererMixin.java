// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.GpuTimer;
import net.chimera.render.PreSkyPasses;
import net.chimera.render.TerrainLayers;
import net.chimera.render.shader.FamilyBufferSource;
import net.chimera.render.shader.InstancedPasses;
import net.chimera.render.shader.PackUniformProvider;
import net.chimera.render.shader.TerrainVertexUniforms;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.vulkanmod.render.chunk.ChunkArea;
import net.vulkanmod.render.chunk.WorldRenderer;
import net.vulkanmod.render.chunk.graph.SectionGraph;
import net.vulkanmod.render.vertex.TerrainRenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Chimera's frame around VulkanMod's section layers, each in its Iris rendering phase. Before translucent
 * terrain the deferred passes run ahead of the pack window, whose guarded attachments must not intercept
 * them. Every layer rebinds the main target, since Reforged's renderSectionLayer draws into whatever is bound.
 */
@Mixin(value = WorldRenderer.class, remap = false)
public abstract class WorldRendererMixin {
    @Shadow
    private SectionGraph sectionGraph;

    @WrapMethod(method = "renderSectionLayer")
    private void chimera$terrainLayer(RenderType renderType, double camX, double camY, double camZ,
                                      Matrix4f view, Matrix4f projection, Operation<Void> original) {
        // the camera every area's ChunkOffset is relative to, and the atlas shrink, for Chimera's terrain shaders
        TerrainVertexUniforms.update(camX, camY, camZ);
        TerrainRenderType type = ChimeraRenderer.segmentsActive() ? TerrainRenderType.get(renderType) : null;
        if (type == null) {
            original.call(renderType, camX, camY, camZ, view, projection);
            return;
        }
        var previous = PackUniformProvider.setRenderingPhase(TerrainLayers.phase(type));
        try {
            ChimeraMainPass pass = ChimeraRenderer.getMainPass();
            if (pass == null || !TerrainLayers.drawn(type)) {
                // Reforged still binds a pipeline for a layer it merged away
                if (pass != null) pass.rebindMainTarget();
                original.call(renderType, camX, camY, camZ, view, projection);
                return;
            }
            if (type == TerrainRenderType.TRANSLUCENT) {
                // the deferred passes, then the entity batches separateEntityDraws held back for them
                pass.captureOpaqueDepthBeforeTranslucent();
                FamilyBufferSource.endHeldLevelBatches(pass);
                if (!ChimeraRenderer.shadowPassActive() && InstancedPasses.layers() && chimera$translucentInView()) {
                    pass.depthLayers().behindSurface(
                            () -> original.call(renderType, camX, camY, camZ, view, projection),
                            InstancedPasses::drawBehindSurface);
                }
            }
            GpuTimer.push("terrain", type.name());
            try {
                pass.beginTerrainLayerWindow(type);
                try {
                    pass.rebindMainTarget();
                    // the shadow pass sets its own layers' alpha references (PackShadowPass)
                    if (!ChimeraRenderer.shadowPassActive()) {
                        PackUniformProvider.updateDrawAlphaReference(TerrainLayers.irisAlphaReference(type));
                    }
                    boolean measure = GpuTimer.ENABLED && GpuTimer.beginOpaque(type);
                    try {
                        original.call(renderType, camX, camY, camZ, view, projection);
                    } finally {
                        if (measure) GpuTimer.endOpaque();
                    }
                } finally {
                    pass.endTerrainLayerWindow(type);
                }
            } finally {
                GpuTimer.pop("terrain", type.name());
            }
            // Flywheel's see-through parts come after water, as Colorwheel draws them, so that water shows through a
            // train's windows; those behind the water have drawn (DepthLayers)
            if (type == TerrainRenderType.TRANSLUCENT && !ChimeraRenderer.shadowPassActive()) {
                InstancedPasses.drawTranslucent();
            }
        } finally {
            PackUniformProvider.setRenderingPhase(previous);
        }
    }

    /** As renderSectionLayer finds what to draw. */
    @Unique
    private boolean chimera$translucentInView() {
        var areas = this.sectionGraph.getChunkAreaQueue().queue();
        for (int index = 0; index < areas.size(); index++) {
            ChunkArea area = areas.get(index);
            if (area.sectionQueue.size() > 0
                    && area.getDrawBuffers().getAreaBuffer(TerrainRenderType.TRANSLUCENT) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Skips the frame's section setup when the shadow pass already ran it before the sky (PreSkyPasses);
     * a second run would reset the indirect draws the shadow pass recorded.
     */
    @WrapMethod(method = "setupRenderer")
    private void chimera$setupOnce(Camera camera, Frustum frustum, boolean capturedFrustum, boolean spectator,
                                   Operation<Void> original) {
        if (PreSkyPasses.consumeSetupRanEarly()) return;
        original.call(camera, frustum, capturedFrustum, spectator);
    }

    /**
     * Keeps back faces culled on every layer, as vanilla and upstream VulkanMod do; Reforged draws translucent
     * terrain unculled, so water's reversed copy overwrites the surface lit from below.
     */
    @WrapWithCondition(method = "renderSectionLayer", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;disableCull()V"), require = 1)
    private boolean chimera$keepBackFacesCulled() {
        return !ChimeraRenderer.segmentsActive();
    }

    @Inject(method = "renderSectionLayer",
            at = @At(value = "INVOKE",
                    target = "Lnet/vulkanmod/vulkan/texture/VTextureSelector;"
                            + "bindShaderTextures(Lnet/vulkanmod/vulkan/shader/Pipeline;)V",
                    shift = At.Shift.AFTER),
            require = 1)
    private void chimera$bindTerrainImages(RenderType renderType, double camX, double camY,
            double camZ, Matrix4f modelView, Matrix4f projection, CallbackInfo ci) {
        if (!ChimeraRenderer.segmentsActive()) return;
        TerrainRenderType type = TerrainRenderType.get(renderType);
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (pass != null && type != null && TerrainLayers.drawn(type)) pass.bindTerrainImagesAfterSelector(type);
    }
}
