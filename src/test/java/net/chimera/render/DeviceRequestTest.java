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
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.lwjgl.vulkan.VK10.VK_ERROR_FEATURE_NOT_PRESENT;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/** A driver that refuses an optional part of the device gets the game's own request again, without a trace of it. */
final class DeviceRequestTest {
    private static final String PLAIN = "[game] queues 1 chain game's float16 true timeline false pointers false";
    private static final String QUEUES = "[game] queues 2 chain game's float16 true timeline true pointers false";
    private static final String FEATURES =
            "[game, fsr] queues 1 chain longer float16 true timeline false pointers true";
    private static final String BOTH = "[game, fsr] queues 2 chain longer float16 true timeline true pointers true";
    private static final int REFUSED = VK_ERROR_FEATURE_NOT_PRESENT;

    private final List<String> heard = new ArrayList<>();
    private final List<String> settled = new ArrayList<>();
    private final List<String> toBlame = new ArrayList<>();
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

    /** What AMD's Frame Generation adds: a queue, and a flag in a struct of the game's. */
    private boolean addQueues(VkDeviceCreateInfo info, MemoryStack stack) {
        info.pQueueCreateInfos(VkDeviceQueueCreateInfo.calloc(2, stack));
        vulkan12.timelineSemaphore(true);
        return true;
    }

    /** What FSR 4 adds: an extension, a struct of its own, and a flag in the game's. */
    private boolean addFeatures(VkDeviceCreateInfo info, MemoryStack stack) {
        info.ppEnabledExtensionNames(stack.pointers(stack.UTF8("game"), stack.UTF8("fsr")));
        info.pNext(VkPhysicalDeviceDynamicRenderingFeaturesKHR.calloc(stack).sType$Default());
        vulkan11.variablePointers(true);
        return true;
    }

    private int create(boolean queues, boolean features, int... results) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vulkan12.sType$Default().shaderFloat16(true);
            VkDeviceCreateInfo info = VkDeviceCreateInfo.calloc(stack).sType$Default()
                    .pNext(vulkan11.sType$Default()).pNext(vulkan12)
                    .pQueueCreateInfos(VkDeviceQueueCreateInfo.calloc(1, stack))
                    .ppEnabledExtensionNames(stack.pointers(stack.UTF8("game")));
            int[] calls = {0};
            return DeviceRequest.create(info, List.of(
                    part("queues", () -> queues && addQueues(info, stack)),
                    part("features", () -> features && addFeatures(info, stack))), () -> {
                heard.add(asks(info));
                return results[calls[0]++];
            });
        } finally {
            vulkan11.free();
            vulkan12.free();
        }
    }

    private DeviceRequest.Part part(String name, BooleanSupplier add) {
        return new DeviceRequest.Part() {
            @Override
            public boolean add() {
                return add.getAsBoolean();
            }

            @Override
            public void refused(int result) {
                heard.add(name + " refused " + result);
            }

            @Override
            public void settled(boolean blamed) {
                if (blamed) toBlame.add(name);
                settled.add(name);
            }
        };
    }

    @Test
    void aDeviceThatIsMadeKeepsItsParts() {
        assertEquals(VK_SUCCESS, create(true, true, VK_SUCCESS));
        assertEquals(List.of(BOTH), heard);
        assertEquals(List.of("queues", "features"), settled);
        assertEquals(List.of(), toBlame);
    }

    /** The part without which the device stood is to blame; one that came off before it may be innocent. */
    @Test
    void onlyTheLastPartToComeOffIsToBlame() {
        create(true, true, REFUSED, VK_SUCCESS);
        assertEquals(List.of("features"), toBlame);
    }

    @Test
    void whatCameOffBeforeItIsNot() {
        create(true, true, REFUSED, REFUSED, VK_SUCCESS);
        assertEquals(List.of("queues"), toBlame);
        assertEquals(List.of("queues", "features"), settled);
    }

    /** A driver that refuses only FSR 4's features costs the player only FSR 4. */
    @Test
    void theLastPartComesOffAlone() {
        assertEquals(VK_SUCCESS, create(true, true, REFUSED, VK_SUCCESS));
        assertEquals(List.of(BOTH, "features refused " + REFUSED, QUEUES), heard);
    }

    @Test
    void refusedPartsLeaveNoTrace() {
        assertEquals(VK_SUCCESS, create(true, true, REFUSED, REFUSED, VK_SUCCESS));
        assertEquals(List.of(BOTH, "features refused " + REFUSED, QUEUES, "queues refused " + REFUSED, PLAIN), heard);
    }

    /** A part that put on nothing isn't refused, whichever it is. */
    @Test
    void onlyWhatWasAddedComesOff() {
        assertEquals(VK_SUCCESS, create(false, true, REFUSED, VK_SUCCESS));
        assertEquals(List.of(FEATURES, "features refused " + REFUSED, PLAIN), heard);
    }

    @Test
    void aLonePartOfTheOtherKindComesOffToo() {
        assertEquals(VK_SUCCESS, create(true, false, REFUSED, VK_SUCCESS));
        assertEquals(List.of(QUEUES, "queues refused " + REFUSED, PLAIN), heard);
    }

    /** Without a part there is nothing to leave out, so a failure is the game's own. */
    @Test
    void aPlainRequestIsMadeOnce() {
        assertEquals(REFUSED, create(false, false, REFUSED));
        assertEquals(List.of(PLAIN), heard);
    }

    /** A part can break the driver or lose the card, so that nothing makes a device: they stay noted. */
    @Test
    void itStopsAtTheGamesOwnRequestAndClearsNobody() {
        assertEquals(REFUSED, create(true, true, REFUSED, REFUSED, REFUSED));
        assertEquals(PLAIN, heard.getLast());
        assertEquals(5, heard.size());
        assertEquals(List.of(), settled);
    }
}
