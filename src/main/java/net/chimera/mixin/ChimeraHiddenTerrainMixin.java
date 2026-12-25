// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.chimera.render.HiddenTerrain;
import net.minecraft.client.renderer.RenderType;
import net.vulkanmod.render.chunk.WorldRenderer;
import net.vulkanmod.render.chunk.graph.SectionGraph;
import net.vulkanmod.render.vertex.TerrainRenderType;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Opens each terrain layer to HiddenTerrain once its state is set, and closes it before that state goes. */
@Mixin(value = WorldRenderer.class, remap = false)
public abstract class ChimeraHiddenTerrainMixin {
    @Shadow private SectionGraph sectionGraph;

    @WrapOperation(method = "renderSectionLayer", at = @At(value = "INVOKE",
            target = "Lnet/vulkanmod/render/PipelineManager;getTerrainShader("
                    + "Lnet/vulkanmod/render/vertex/TerrainRenderType;)"
                    + "Lnet/vulkanmod/vulkan/shader/GraphicsPipeline;"), require = 1)
    private GraphicsPipeline chimera$openLayer(TerrainRenderType type, Operation<GraphicsPipeline> original,
                                               RenderType renderType, double camX, double camY, double camZ,
                                               Matrix4f modelView, Matrix4f projection) {
        GraphicsPipeline program = original.call(type);
        HiddenTerrain.open(program, type, sectionGraph.getChunkAreaQueue().queue(), camX, camY, camZ);
        return program;
    }

    @Inject(method = "renderSectionLayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderType;clearRenderState()V"), require = 1)
    private void chimera$closeLayer(RenderType renderType, double camX, double camY, double camZ, Matrix4f modelView,
                                    Matrix4f projection, CallbackInfo ci) {
        HiddenTerrain.close(camX, camY, camZ);
    }
}
