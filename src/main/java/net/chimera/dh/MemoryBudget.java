// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;

import java.util.Set;
import net.vulkanmod.vulkan.device.DeviceManager;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTMemoryBudget;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryBudgetPropertiesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties2;

/**
 * Whether another page still leaves room for everything else the game allocates. VulkanMod throws when an allocation
 * fails, and its own chunk buffers would crash the game, so LODs stop well before.
 */
final class MemoryBudget {
    /** What stays free for terrain, a shader pack's images and other programs. */
    private static final long RESERVE = 512L << 20;
    private static Boolean reported;

    private MemoryBudget() {
    }

    static boolean fits(long bytes, boolean deviceMemory) {
        if (reported == null) {
            reported = DeviceManager.device.getUnsupportedExtensions(
                    Set.of(EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME)).isEmpty();
        }
        return fits(DeviceManager.physicalDevice, reported, bytes, deviceMemory);
    }

    /** @param reported whether the driver says what the program may use; it is a query, so nothing is enabled */
    static boolean fits(VkPhysicalDevice device, boolean reported, long bytes, boolean deviceMemory) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceMemoryBudgetPropertiesEXT budget =
                    VkPhysicalDeviceMemoryBudgetPropertiesEXT.calloc(stack).sType$Default();
            VkPhysicalDeviceMemoryProperties2 properties = VkPhysicalDeviceMemoryProperties2.calloc(stack)
                    .sType$Default().pNext(reported ? budget.address() : 0);
            VK11.vkGetPhysicalDeviceMemoryProperties2(device, properties);
            int heap = heap(properties.memoryProperties(),
                    deviceMemory ? VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT : VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT);
            long size = properties.memoryProperties().memoryHeaps(heap).size();
            return reported ? fits(bytes, size, budget.heapBudget(heap), budget.heapUsage(heap))
                    : bytes <= size / 8;
        }
    }

    /** Small heaps, as integrated GPUs may have, keep a quarter instead of the whole reserve. */
    static boolean fits(long bytes, long heap, long budget, long used) {
        return used + bytes + Math.min(RESERVE, heap / 4) <= budget;
    }

    /** The heap of the first memory type with {@code property}, which is the one the allocator takes. */
    private static int heap(VkPhysicalDeviceMemoryProperties memory, int property) {
        for (int type = 0; type < memory.memoryTypeCount(); type++) {
            if ((memory.memoryTypes(type).propertyFlags() & property) != 0) return memory.memoryTypes(type).heapIndex();
        }
        return 0;
    }
}
