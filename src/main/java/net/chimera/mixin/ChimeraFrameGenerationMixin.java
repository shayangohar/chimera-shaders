// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.framegen.FrameGeneration;
import net.vulkanmod.vulkan.Vulkan;
import org.lwjgl.PointerBuffer;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Frame Generation's hooks into VulkanMod's start: Streamline starts before any Vulkan call, and makes the
 * instance and the surface, and waits for the device, in VulkanMod's place while it runs.
 */
@Mixin(value = Vulkan.class, remap = false)
public abstract class ChimeraFrameGenerationMixin {
    @Inject(method = "initVulkan", at = @At("HEAD"), require = 1)
    private static void chimera$startStreamline(long window, CallbackInfo info) {
        FrameGeneration.start();
    }

    @Redirect(
            method = "createInstance",
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/VK10;vkCreateInstance(Lorg/lwjgl/vulkan/VkInstanceCreateInfo;"
                            + "Lorg/lwjgl/vulkan/VkAllocationCallbacks;Lorg/lwjgl/PointerBuffer;)I"),
            require = 1
    )
    private static int chimera$createInstance(VkInstanceCreateInfo createInfo, VkAllocationCallbacks allocator,
            PointerBuffer instance) {
        return FrameGeneration.createInstance(createInfo, instance);
    }

    @Redirect(
            method = "createSurface",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFWVulkan;nglfwCreateWindowSurface(JJJJ)I"),
            require = 1
    )
    private static int chimera$createSurface(long instance, long window, long allocator, long surface) {
        return FrameGeneration.createSurface(instance, window, surface);
    }

    @Redirect(
            method = {"waitIdle", "cleanUp"},
            at = @At(value = "INVOKE", target =
                    "Lorg/lwjgl/vulkan/VK10;vkDeviceWaitIdle(Lorg/lwjgl/vulkan/VkDevice;)I"),
            require = 2
    )
    private static int chimera$waitIdle(VkDevice device) {
        return FrameGeneration.waitIdle(device);
    }
}
