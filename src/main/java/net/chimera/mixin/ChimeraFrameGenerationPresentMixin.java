// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.framegen.FrameGeneration;
import net.vulkanmod.vulkan.Renderer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.nio.IntBuffer;

/** Acquires and presents VulkanMod's frames through Streamline while Streamline runs. */
@Mixin(value = Renderer.class, remap = false)
public abstract class ChimeraFrameGenerationPresentMixin {
    @Redirect(
            method = "beginFrame",
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/KHRSwapchain;vkAcquireNextImageKHR(Lorg/lwjgl/vulkan/VkDevice;JJJJ"
                            + "Ljava/nio/IntBuffer;)I"),
            require = 1
    )
    private int chimera$acquire(VkDevice device, long swapchain, long timeout, long semaphore, long fence,
            IntBuffer index) {
        return FrameGeneration.acquire(device, swapchain, timeout, semaphore, fence, index);
    }

    @Redirect(
            method = "submitFrame",
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/KHRSwapchain;vkQueuePresentKHR(Lorg/lwjgl/vulkan/VkQueue;"
                            + "Lorg/lwjgl/vulkan/VkPresentInfoKHR;)I"),
            require = 1
    )
    private int chimera$present(VkQueue queue, VkPresentInfoKHR presentInfo) {
        return FrameGeneration.present(queue, presentInfo);
    }
}
