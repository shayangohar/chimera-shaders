// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBaseOutStructure;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceDynamicRenderingFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan13Features;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.vulkan.KHRDynamicRendering.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES_KHR;
import static org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES;
import static org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;
import static org.lwjgl.vulkan.VK13.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;

/**
 * Chimera's device features join the structs VulkanMod's create info already chains, each struct type
 * once, merging into any struct the host chains itself.
 */
final class DeviceFeatureChainTest {
    private static final Set<String> VULKAN12 = Set.of("shaderFloat16", "shaderInt8");

    @Test
    void reforgedsChainGainsChimerasStructs() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDeviceCreateInfo info = VkDeviceCreateInfo.calloc(stack).sType$Default()
                    .pNext(VkPhysicalDeviceVulkan11Features.calloc(stack).sType$Default());
            DeviceFeatureChain.apply(info, stack, VULKAN12, true, false);
            assertEquals(List.of(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES_KHR,
                    VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES,
                    VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES), sTypes(info));
            VkPhysicalDeviceVulkan12Features vulkan12 = VkPhysicalDeviceVulkan12Features.create(
                    DeviceFeatureChain.find(info.pNext(), VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES));
            assertTrue(vulkan12.shaderFloat16() && vulkan12.shaderInt8());
            assertFalse(vulkan12.storageBuffer8BitAccess(), "only the offered features");
            assertTrue(VkPhysicalDeviceDynamicRenderingFeaturesKHR.create(DeviceFeatureChain.find(info.pNext(),
                    VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES_KHR)).dynamicRendering());
        }
    }

    @Test
    void aHostsOwnStructsAreMergedInto() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceVulkan12Features hostVulkan12 = VkPhysicalDeviceVulkan12Features.calloc(stack)
                    .sType$Default().descriptorIndexing(true);
            VkPhysicalDeviceDynamicRenderingFeaturesKHR hostDynamic = VkPhysicalDeviceDynamicRenderingFeaturesKHR
                    .calloc(stack).sType$Default();
            VkDeviceCreateInfo info = VkDeviceCreateInfo.calloc(stack).sType$Default()
                    .pNext(hostVulkan12).pNext(hostDynamic);
            DeviceFeatureChain.apply(info, stack, VULKAN12, true, false);
            assertEquals(List.of(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES_KHR,
                    VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES), sTypes(info));
            assertTrue(hostVulkan12.descriptorIndexing() && hostVulkan12.shaderFloat16()
                    && hostVulkan12.shaderInt8(), "the host's features stay, Chimera's join them");
            assertTrue(hostDynamic.dynamicRendering());
        }
    }

    @Test
    void aVulkan13StructTakesDynamicRenderingItself() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceVulkan13Features hostVulkan13 = VkPhysicalDeviceVulkan13Features.calloc(stack)
                    .sType$Default();
            VkDeviceCreateInfo info = VkDeviceCreateInfo.calloc(stack).sType$Default().pNext(hostVulkan13);
            DeviceFeatureChain.apply(info, stack, Set.of(), true, false);
            assertEquals(List.of(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES), sTypes(info),
                    "no dynamic rendering struct beside a Vulkan 1.3 one, and no empty 1.2 struct");
            assertTrue(hostVulkan13.dynamicRendering());
        }
    }

    @Test
    void aDeviceWithoutDynamicRenderingGetsNoStruct() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDeviceCreateInfo info = VkDeviceCreateInfo.calloc(stack).sType$Default();
            DeviceFeatureChain.apply(info, stack, Set.of(), false, false);
            assertEquals(NULL, info.pNext());
        }
    }

    /** NGX reads buffers by device address, so its extensions bring the feature, alone or with the others. */
    @Test
    void ngxGetsBufferDeviceAddress() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDeviceCreateInfo info = VkDeviceCreateInfo.calloc(stack).sType$Default();
            DeviceFeatureChain.apply(info, stack, Set.of(), false, true);
            assertEquals(List.of(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES), sTypes(info));
            assertTrue(VkPhysicalDeviceVulkan12Features.create(info.pNext()).bufferDeviceAddress());
            VkDeviceCreateInfo withPacks = VkDeviceCreateInfo.calloc(stack).sType$Default();
            DeviceFeatureChain.apply(withPacks, stack, VULKAN12, false, false);
            assertFalse(VkPhysicalDeviceVulkan12Features.create(withPacks.pNext()).bufferDeviceAddress(),
                    "only with NGX");
        }
    }

    private static List<Integer> sTypes(VkDeviceCreateInfo info) {
        List<Integer> types = new ArrayList<>();
        for (VkBaseOutStructure at = info.pNext() == NULL ? null : VkBaseOutStructure.create(info.pNext());
             at != null; at = at.pNext()) {
            types.add(at.sType());
        }
        return types;
    }
}
