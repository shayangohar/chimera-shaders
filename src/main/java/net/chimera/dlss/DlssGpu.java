// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties;

/** The GPU the game runs on; FP8 (RTX 40 and newer, chip IDs from 0x2600) runs DLSS's presets M and L fast. */
public record DlssGpu(String name, boolean nvidia, boolean fp8) {
    private static final int NVIDIA = 0x10DE;

    public static DlssGpu of(VkPhysicalDevice device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(device, properties);
            return of(properties.deviceNameString(), properties.vendorID(), properties.deviceID());
        }
    }

    static DlssGpu of(String name, int vendor, int device) {
        return new DlssGpu(name, vendor == NVIDIA, vendor == NVIDIA && device >= 0x2600);
    }

    /** Auto's model: NVIDIA's per mode with FP8, else K. */
    public Ngx.Preset autoModel() {
        return fp8 ? Ngx.Preset.AUTO : Ngx.Preset.K;
    }
}
