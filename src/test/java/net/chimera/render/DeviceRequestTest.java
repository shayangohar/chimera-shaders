// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceDynamicRenderingFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.lwjgl.vulkan.VK10.VK_ERROR_FEATURE_NOT_PRESENT;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/** A driver that refuses an optional part of the device gets the game's own request again, without a trace of it. */
final class DeviceRequestTest {
    private final List<String> heard = new ArrayList<>();
    private final VkPhysicalDeviceVulkan12Features vulkan12 = VkPhysicalDeviceVulkan12Features.calloc();
    private final VkPhysicalDeviceVulkan11Features vulkan11 = VkPhysicalDeviceVulkan11Features.calloc();

    /** What {@code info} asks for, as a driver reads it. */
    private String asks(VkDeviceCreateInfo info) {
        List<String> names = new ArrayList<>();
        for (int name = 0; name < info.enabledExtensionCount(); name++) {
            names.add(info.ppEnabledExtensionNames().getStringUTF8(name));
        }
        return names + " queues " + info.pQueueCreateInfos().remaining() + " chain "
                + (info.pNext() == vulkan12.address() ? "game's" : "longer") + " float16 " + vulkan12.shaderFloat16()
                + " timeline " + vulkan12.timelineSemaphore() + " pointers " + vulkan11.variablePointers();
    }

    /** Everything FSR adds: an extension, a queue, a struct of its own and flags in the game's structs. */
    private boolean add(VkDeviceCreateInfo info, MemoryStack stack) {
        info.ppEnabledExtensionNames(stack.pointers(stack.UTF8("game"), stack.UTF8("fsr")));
        info.pQueueCreateInfos(VkDeviceQueueCreateInfo.calloc(2, stack));
        info.pNext(VkPhysicalDeviceDynamicRenderingFeaturesKHR.calloc(stack).sType$Default());
        vulkan12.timelineSemaphore(true);
        vulkan11.variablePointers(true);
        return true;
    }

    private int create(boolean adds, int... results) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vulkan12.sType$Default().shaderFloat16(true);
            VkDeviceCreateInfo info = VkDeviceCreateInfo.calloc(stack).sType$Default()
                    .pNext(vulkan11.sType$Default()).pNext(vulkan12)
                    .pQueueCreateInfos(VkDeviceQueueCreateInfo.calloc(1, stack))
                    .ppEnabledExtensionNames(stack.pointers(stack.UTF8("game")));
            int[] calls = {0};
            return DeviceRequest.create(info, () -> adds && add(info, stack), () -> {
                heard.add(asks(info));
                return results[calls[0]++];
            }, result -> heard.add("refused " + result));
        } finally {
            vulkan11.free();
            vulkan12.free();
        }
    }

    private static final String PLAIN = "[game] queues 1 chain game's float16 true timeline false pointers false";
    private static final String WITH = "[game, fsr] queues 2 chain longer float16 true timeline true pointers true";

    @Test
    void aRefusedPartLeavesNoTrace() {
        assertEquals(VK_SUCCESS, create(true, VK_ERROR_FEATURE_NOT_PRESENT, VK_SUCCESS));
        assertEquals(List.of(WITH, "refused " + VK_ERROR_FEATURE_NOT_PRESENT, PLAIN), heard);
    }

    @Test
    void aDeviceThatIsMadeKeepsThePart() {
        assertEquals(VK_SUCCESS, create(true, VK_SUCCESS));
        assertEquals(List.of(WITH), heard);
    }

    /** Without a part there is nothing to leave out, so a failure is the game's own. */
    @Test
    void aPlainRequestIsMadeOnce() {
        assertEquals(VK_ERROR_FEATURE_NOT_PRESENT, create(false, VK_ERROR_FEATURE_NOT_PRESENT));
        assertEquals(List.of(PLAIN), heard);
    }

    /** The second failure is the game's own too. */
    @Test
    void itTriesOnlyTwice() {
        assertEquals(VK_ERROR_FEATURE_NOT_PRESENT, create(true, VK_ERROR_FEATURE_NOT_PRESENT,
                VK_ERROR_FEATURE_NOT_PRESENT));
        assertEquals(3, heard.size());
    }
}
