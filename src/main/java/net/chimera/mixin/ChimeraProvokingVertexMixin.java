// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.chimera.render.ProvokingVertex;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Every pipeline VulkanMod creates, Chimera's and packs' among them, takes OpenGL's provoking vertex. */
@Mixin(value = GraphicsPipeline.class, remap = false)
public abstract class ChimeraProvokingVertexMixin {
    /** The rasterization state's last setter; the struct lives on the method's stack frame. */
    @WrapOperation(method = "createGraphicsPipeline", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VkPipelineRasterizationStateCreateInfo;depthBiasEnable(Z)"
                    + "Lorg/lwjgl/vulkan/VkPipelineRasterizationStateCreateInfo;"), require = 1)
    private VkPipelineRasterizationStateCreateInfo chimera$lastVertex(VkPipelineRasterizationStateCreateInfo raster,
            boolean depthBias, Operation<VkPipelineRasterizationStateCreateInfo> original) {
        VkPipelineRasterizationStateCreateInfo info = original.call(raster, depthBias);
        if (ProvokingVertex.last()) ProvokingVertex.chainLast(info, MemoryStack.stackGet());
        return info;
    }
}
