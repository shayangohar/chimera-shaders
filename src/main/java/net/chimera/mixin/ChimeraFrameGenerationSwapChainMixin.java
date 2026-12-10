// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.framegen.FrameGeneration;
import net.vulkanmod.vulkan.framebuffer.SwapChain;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

/** Makes, reads and destroys VulkanMod's swapchain through Streamline while Streamline runs. */
@Mixin(value = SwapChain.class, remap = false)
public abstract class ChimeraFrameGenerationSwapChainMixin {
    @Redirect(
            method = "createSwapChain",
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/KHRSwapchain;vkCreateSwapchainKHR(Lorg/lwjgl/vulkan/VkDevice;"
                            + "Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;Lorg/lwjgl/vulkan/VkAllocationCallbacks;"
                            + "Ljava/nio/LongBuffer;)I"),
            require = 1
    )
    private int chimera$createSwapchain(VkDevice device, VkSwapchainCreateInfoKHR createInfo,
            VkAllocationCallbacks allocator, LongBuffer swapchain) {
        return FrameGeneration.createSwapchain(device, createInfo, swapchain);
    }

    @Redirect(
            method = {"createSwapChain", "cleanUp"},
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/KHRSwapchain;vkDestroySwapchainKHR(Lorg/lwjgl/vulkan/VkDevice;J"
                            + "Lorg/lwjgl/vulkan/VkAllocationCallbacks;)V"),
            require = 3
    )
    private void chimera$destroySwapchain(VkDevice device, long swapchain, VkAllocationCallbacks allocator) {
        FrameGeneration.destroySwapchain(device, swapchain);
    }

    @Redirect(
            method = "createSwapChain",
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/KHRSwapchain;vkGetSwapchainImagesKHR(Lorg/lwjgl/vulkan/VkDevice;J"
                            + "Ljava/nio/IntBuffer;Ljava/nio/LongBuffer;)I"),
            require = 2
    )
    private int chimera$swapchainImages(VkDevice device, long swapchain, IntBuffer count, LongBuffer images) {
        return FrameGeneration.swapchainImages(device, swapchain, count, images);
    }
}
