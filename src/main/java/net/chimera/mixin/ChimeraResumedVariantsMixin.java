// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.ResumedVariants;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Shows ResumedVariants each pipeline as it is bound, once the pass it draws in is open. */
@Mixin(value = Renderer.class, remap = false)
public abstract class ChimeraResumedVariantsMixin {
    @Inject(method = "bindGraphicsPipeline", at = @At(value = "INVOKE",
            target = "Lnet/vulkanmod/vulkan/shader/PipelineState;getCurrentPipelineState("
                    + "Lnet/vulkanmod/vulkan/framebuffer/RenderPass;)"
                    + "Lnet/vulkanmod/vulkan/shader/PipelineState;"), require = 1)
    private void chimera$resumedVariant(GraphicsPipeline pipeline, CallbackInfo ci) {
        ResumedVariants.bound(pipeline);
    }
}
