// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.ChimeraDepthViewOverride;
import net.vulkanmod.vulkan.shader.descriptor.ImageDescriptor;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Supplies Chimera's depth-only views for sampled depth-stencil images: a conversion's, or a registered one. */
@Mixin(value = ImageDescriptor.class, remap = false)
public abstract class ChimeraImageDescriptorMixin {
    @Inject(method = "getImageView(Lnet/vulkanmod/vulkan/texture/VulkanImage;)J",
            at = @At("HEAD"), cancellable = true, require = 1)
    private void chimera$depthOnlyView(
            VulkanImage image,
            CallbackInfoReturnable<Long> callback
    ) {
        long view = ChimeraDepthViewOverride.viewFor(image);
        if (view != 0L) {
            callback.setReturnValue(view);
        }
    }
}
