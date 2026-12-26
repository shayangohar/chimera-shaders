// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceDriverProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;

import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK10.VK_VERSION_MAJOR;
import static org.lwjgl.vulkan.VK10.VK_VERSION_MINOR;
import static org.lwjgl.vulkan.VK10.VK_VERSION_PATCH;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2;

/**
 * One block of the log on what AMD's libraries met and chose, for a card nobody here has. It names no file, as a
 * path holds the player's name.
 */
public final class FsrReport {
    private final List<String> lines = new ArrayList<>();

    /** A block headed by {@code title} and the graphics card. */
    public FsrReport(String title, VkPhysicalDevice device) {
        lines.add(title);
        add("card", card(device));
    }

    public FsrReport add(String name, String text) {
        lines.add("    " + name + ": " + text);
        return this;
    }

    @Override
    public String toString() {
        return String.join(System.lineSeparator(), lines);
    }

    /** The card, its driver and the Vulkan it offers. */
    private static String card(VkPhysicalDevice device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceDriverProperties driver = VkPhysicalDeviceDriverProperties.calloc(stack).sType$Default();
            VkPhysicalDeviceProperties2 properties = VkPhysicalDeviceProperties2.calloc(stack).sType$Default()
                    .pNext(driver.address());
            vkGetPhysicalDeviceProperties2(device, properties);
            VkPhysicalDeviceProperties card = properties.properties();
            int vulkan = card.apiVersion();
            return String.format("%s (vendor 0x%04x, device 0x%04x), %s %s, Vulkan %d.%d.%d", card.deviceNameString(),
                    card.vendorID(), card.deviceID(), driver.driverNameString(), driver.driverInfoString(),
                    VK_VERSION_MAJOR(vulkan), VK_VERSION_MINOR(vulkan), VK_VERSION_PATCH(vulkan));
        }
    }
}
