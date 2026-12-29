// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties;

/** A graphics card by Vulkan's numbers for it. An update or a rollback of its driver makes it another. */
public record GraphicsCard(int vendor, int device, int driver) {
    private static final int NVIDIA = 0x10DE;
    private static final int AMD = 0x1002;
    private static final Pattern NUMBERS = Pattern.compile("([0-9a-f]{8}):([0-9a-f]{8}):([0-9a-f]{8})");

    public static GraphicsCard of(VkPhysicalDevice device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(device, properties);
            return new GraphicsCard(properties.vendorID(), properties.deviceID(), properties.driverVersion());
        }
    }

    /** The card that {@link #toString} wrote as {@code text}; null for anything else. */
    static GraphicsCard parse(String text) {
        Matcher numbers = NUMBERS.matcher(text.strip());
        return !numbers.matches() ? null : new GraphicsCard(Integer.parseUnsignedInt(numbers.group(1), 16),
                Integer.parseUnsignedInt(numbers.group(2), 16), Integer.parseUnsignedInt(numbers.group(3), 16));
    }

    public boolean nvidia() {
        return vendor == NVIDIA;
    }

    public boolean amd() {
        return vendor == AMD;
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "%08x:%08x:%08x", vendor, device, driver);
    }
}
