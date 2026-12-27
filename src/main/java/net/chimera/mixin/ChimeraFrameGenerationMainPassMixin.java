// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.framegen.FrameGeneration;
import net.vulkanmod.vulkan.pass.DefaultMainPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Ends VulkanMod's own frames, as in a menu, in the layout Frame Generation's swapchain reads. */
@Mixin(value = DefaultMainPass.class, remap = false)
public abstract class ChimeraFrameGenerationMainPassMixin {
    @ModifyArg(
            method = "end",
            at = @At(value = "INVOKE", target =
                    "Lnet/vulkanmod/vulkan/texture/VulkanImage;transitionImageLayout("
                            + "Lorg/lwjgl/system/MemoryStack;Lorg/lwjgl/vulkan/VkCommandBuffer;I)V"),
            index = 2,
            require = 1
    )
    private int chimera$presentLayout(int layout) {
        return FrameGeneration.presentLayout();
    }
}
