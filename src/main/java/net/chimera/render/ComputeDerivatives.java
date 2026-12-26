// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.NVComputeShaderDerivatives;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceComputeShaderDerivativesFeaturesNV;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2;

/**
 * Compute shader derivatives over groups in a line, which a shader of AMD's FSR declares. FSR still tries to run
 * where they aren't offered, as AMD's own sample does.
 */
public final class ComputeDerivatives {
    /** Newer than LWJGL's names; its features struct is the older NVIDIA extension's, renamed. */
    public static final String EXTENSION = "VK_KHR_compute_shader_derivatives";

    private ComputeDerivatives() {}

    /** Whether FSR may run here and {@code device} offers them. */
    public static boolean wanted(VkPhysicalDevice device) {
        if (Platform.get() != Platform.WINDOWS || !ChimeraDevice.supportsExtension(device, EXTENSION)) return false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceComputeShaderDerivativesFeaturesNV features =
                    VkPhysicalDeviceComputeShaderDerivativesFeaturesNV.calloc(stack).sType$Default();
            vkGetPhysicalDeviceFeatures2(device,
                    VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(features.address()));
            return features.computeDerivativeGroupLinear();
        }
    }

    /** Asks for them on {@code info}'s chain; {@code stack} must outlast vkCreateDevice. */
    public static void enable(VkDeviceCreateInfo info, MemoryStack stack) {
        info.pNext(VkPhysicalDeviceComputeShaderDerivativesFeaturesNV.calloc(stack).sType$Default()
                .computeDerivativeGroupLinear(true).pNext(info.pNext()).address());
    }

    /** Whether {@code info} asks for them. */
    public static boolean on(VkDeviceCreateInfo info) {
        return DeviceFeatureChain.find(info.pNext(), NVComputeShaderDerivatives
                .VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_COMPUTE_SHADER_DERIVATIVES_FEATURES_NV) != NULL;
    }
}
