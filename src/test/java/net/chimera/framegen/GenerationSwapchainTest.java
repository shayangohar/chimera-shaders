// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.system.MemoryUtil.memGetLong;

class GenerationSwapchainTest {
    private static final long OLD = 0x1000;
    private static final long NEW = 0x2000;

    /** Streamline's calls in the order they came. */
    private static final class Recorded implements GenerationSwapchain.Calls {
        final List<String> calls = new ArrayList<>();
        int loadResult = Streamline.OK;
        /** The old swapchain each create was handed. */
        long createdFrom = -1;

        @Override
        public int create(long createInfo, long swapchainOut) {
            createdFrom = VkSwapchainCreateInfoKHR.create(createInfo).oldSwapchain();
            calls.add("create");
            return 0;
        }

        @Override
        public void destroy(long swapchain) {
            calls.add("destroy " + Long.toHexString(swapchain));
        }

        @Override
        public void stop() {
            calls.add("stop");
        }

        @Override
        public int setLoaded(boolean loaded) {
            calls.add(loaded ? "load" : "unload");
            return loadResult;
        }
    }

    @Test
    void aResizeKeepsThePluginAndVulkanModsOrder() {
        GenerationSwapchain swapchain = new GenerationSwapchain();
        Recorded streamline = new Recorded();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            swapchain.create(streamline, VkSwapchainCreateInfoKHR.calloc(stack).oldSwapchain(OLD), 0, true);
            swapchain.destroy(streamline, OLD);
        }
        assertEquals(List.of("stop", "create", "stop", "destroy 1000"), streamline.calls,
                "generation stops ahead of the resize");
        assertEquals(OLD, streamline.createdFrom, "the new swapchain is made from the old");
    }

    @Test
    void thePluginUnloadsOnlyBetweenSwapchains() {
        GenerationSwapchain swapchain = new GenerationSwapchain();
        Recorded streamline = new Recorded();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSwapchainCreateInfoKHR info = VkSwapchainCreateInfoKHR.calloc(stack).oldSwapchain(OLD);
            swapchain.create(streamline, info, 0, false);
            assertEquals(0, memGetLong(info.address() + VkSwapchainCreateInfoKHR.OLDSWAPCHAIN));
            // VulkanMod destroys the old swapchain after making the new one
            swapchain.destroy(streamline, OLD);
        }
        assertEquals(List.of("stop", "destroy 1000", "unload", "create"), streamline.calls);
        assertEquals(0, streamline.createdFrom, "a destroyed swapchain can't seed the new one");
        assertFalse(swapchain.loaded());
    }

    @Test
    void thePluginLoadsOnlyBetweenSwapchains() {
        GenerationSwapchain swapchain = new GenerationSwapchain();
        Recorded streamline = new Recorded();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            swapchain.create(streamline, VkSwapchainCreateInfoKHR.calloc(stack), 0, false);
            streamline.calls.clear();
            swapchain.create(streamline, VkSwapchainCreateInfoKHR.calloc(stack).oldSwapchain(OLD), 0, true);
            swapchain.destroy(streamline, OLD);
        }
        assertEquals(List.of("stop", "destroy 1000", "load", "create"), streamline.calls);
        assertTrue(swapchain.loaded());
    }

    @Test
    void aSwapchainDestroyedEarlyIsSkippedOnce() {
        GenerationSwapchain swapchain = new GenerationSwapchain();
        Recorded streamline = new Recorded();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            swapchain.create(streamline, VkSwapchainCreateInfoKHR.calloc(stack).oldSwapchain(OLD), 0, false);
            swapchain.destroy(streamline, OLD);
            streamline.calls.clear();
            // the driver may hand the next swapchain the same handle
            swapchain.destroy(streamline, OLD);
            swapchain.destroy(streamline, NEW);
        }
        assertEquals(List.of("stop", "destroy 1000", "stop", "destroy 2000"), streamline.calls);
    }

    @Test
    void aPluginThatWontChangeStaysAsItIs() {
        GenerationSwapchain swapchain = new GenerationSwapchain();
        Recorded streamline = new Recorded();
        streamline.loadResult = 34;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            swapchain.create(streamline, VkSwapchainCreateInfoKHR.calloc(stack), 0, false);
        }
        assertTrue(swapchain.loaded(), "still loaded, so its swapchain still ends through it");
        assertEquals(List.of("stop", "unload", "create"), streamline.calls);
    }

    @Test
    void noOldSwapchainMeansNoDestroy() {
        GenerationSwapchain swapchain = new GenerationSwapchain();
        Recorded streamline = new Recorded();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            swapchain.create(streamline, VkSwapchainCreateInfoKHR.calloc(stack), 0, false);
            // nothing was destroyed early, so a null handle isn't one to skip
            swapchain.destroy(streamline, 0);
        }
        assertEquals(List.of("stop", "unload", "create", "stop", "destroy 0"), streamline.calls);
    }
}
