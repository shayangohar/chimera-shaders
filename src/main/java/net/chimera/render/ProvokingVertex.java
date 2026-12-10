// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.render;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.vulkan.EXTProvokingVertex.VK_EXT_PROVOKING_VERTEX_EXTENSION_NAME;
import static org.lwjgl.vulkan.EXTProvokingVertex.VK_PROVOKING_VERTEX_MODE_LAST_VERTEX_EXT;
import static org.lwjgl.vulkan.EXTProvokingVertex.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROVOKING_VERTEX_FEATURES_EXT;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceProvokingVertexFeaturesEXT;
import org.lwjgl.vulkan.VkPipelineRasterizationProvokingVertexStateCreateInfoEXT;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;

/**
 * OpenGL's provoking vertex on Vulkan. A flat varying takes each primitive's last vertex in OpenGL, where Iris runs
 * packs, and its first in Vulkan: Complementary's flat sky colour turned the sunset fan, whose first vertex is its
 * opaque centre, into solid triangles. VK_EXT_provoking_vertex's last-vertex mode gives OpenGL's vertex.
 */
public final class ProvokingVertex {
    public static final String EXTENSION = VK_EXT_PROVOKING_VERTEX_EXTENSION_NAME;
    // set as VulkanMod creates the device (ChimeraDeviceFeaturesMixin); false before
    private static volatile boolean last;

    private ProvokingVertex() {}

    /** Whether {@code device} offers last-vertex mode. */
    public static boolean offersLast(VkPhysicalDevice device) {
        if (!ChimeraDevice.supportsExtension(device, EXTENSION)) return false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProvokingVertexFeaturesEXT features =
                    VkPhysicalDeviceProvokingVertexFeaturesEXT.calloc(stack).sType$Default();
            vkGetPhysicalDeviceFeatures2(device,
                    VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(features.address()));
            return features.provokingVertexLast();
        }
    }

    /** Asks for last-vertex mode on {@code info}'s chain, merging into a struct already there. */
    public static void enable(VkDeviceCreateInfo info, MemoryStack stack) {
        long chained = DeviceFeatureChain.find(info.pNext(),
                VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROVOKING_VERTEX_FEATURES_EXT);
        if (chained != NULL) {
            VkPhysicalDeviceProvokingVertexFeaturesEXT.create(chained).provokingVertexLast(true);
            return;
        }
        info.pNext(VkPhysicalDeviceProvokingVertexFeaturesEXT.calloc(stack).sType$Default().provokingVertexLast(true)
                .pNext(info.pNext()).address());
    }

    /** Whether the device was made with last-vertex mode, so pipelines take it. */
    public static boolean last() {
        return last;
    }

    public static void setLast(boolean enabled) {
        last = enabled;
    }

    /** Puts last-vertex mode on a pipeline's rasterization state; {@code stack} must outlast its creation. */
    public static void chainLast(VkPipelineRasterizationStateCreateInfo raster, MemoryStack stack) {
        raster.pNext(VkPipelineRasterizationProvokingVertexStateCreateInfoEXT.calloc(stack).sType$Default()
                .provokingVertexMode(VK_PROVOKING_VERTEX_MODE_LAST_VERTEX_EXT).pNext(raster.pNext()).address());
    }
}
