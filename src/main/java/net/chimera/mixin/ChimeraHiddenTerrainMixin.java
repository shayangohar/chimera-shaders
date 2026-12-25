// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.chimera.render.HiddenTerrain;
import net.minecraft.client.renderer.RenderType;
import net.vulkanmod.render.chunk.WorldRenderer;
import net.vulkanmod.render.chunk.graph.SectionGraph;
import net.vulkanmod.render.vertex.TerrainRenderType;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Opens each run of a terrain layer to HiddenTerrain, its pipeline chosen, and closes it before its state goes. */
@Mixin(value = WorldRenderer.class, remap = false)
public abstract class ChimeraHiddenTerrainMixin {
    @Shadow private SectionGraph sectionGraph;

    @WrapOperation(method = "renderSectionLayer", at = @At(value = "INVOKE",
            target = "Lnet/vulkanmod/vulkan/Renderer;bindGraphicsPipeline("
                    + "Lnet/vulkanmod/vulkan/shader/GraphicsPipeline;)V"), require = 1)
    private void chimera$openLayer(Renderer renderer, GraphicsPipeline program, Operation<Void> original,
                                   RenderType renderType, double camX, double camY, double camZ,
                                   Matrix4f modelView, Matrix4f projection) {
        HiddenTerrain.open(program, TerrainRenderType.get(renderType), sectionGraph.getChunkAreaQueue().queue(),
                camX, camY, camZ);
        original.call(renderer, program);
    }

    @Inject(method = "renderSectionLayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderType;clearRenderState()V"), require = 1)
    private void chimera$closeLayer(RenderType renderType, double camX, double camY, double camZ, Matrix4f modelView,
                                    Matrix4f projection, CallbackInfo ci) {
        HiddenTerrain.close(camX, camY, camZ);
    }
}
