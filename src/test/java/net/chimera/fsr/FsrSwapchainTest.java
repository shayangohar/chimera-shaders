// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.lwjgl.vulkan.KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_SUBOPTIMAL_KHR;
import static org.lwjgl.vulkan.VK10.VK_NOT_READY;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.VK_TIMEOUT;

/** AMD's swapchain as VulkanMod sees it, and what it leaves on the window. */
final class FsrSwapchainTest {
    private static final FsrQueues QUEUES = new FsrQueues(new FsrQueues.Slot(0, 1), new FsrQueues.Slot(1, 0),
            new FsrQueues.Slot(1, 1));
    private final FakeAmd amd = new FakeAmd("3.1.7");
    private final FsrApi api = new FsrApi(amd, new FsrApi.Device(1, 2, 3));

    @AfterEach
    void close() {
        amd.close();
    }

    private FsrSwapchain create() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            return FsrSwapchain.create(api, new FsrApi.Version(1, "3.1.7"), amd, QUEUES,
                    VkSwapchainCreateInfoKHR.calloc(stack));
        }
    }

    /** VulkanMod throws at any answer but success, suboptimal and out of date, and AMD gives others for no fault. */
    @Test
    void vulkanModSeesOnlyAnswersItKnows() {
        FsrSwapchain swapchain = create();
        for (int fine : new int[] {VK_SUCCESS, VK_NOT_READY, VK_TIMEOUT}) {
            amd.presents = fine;
            assertEquals(VK_SUCCESS, swapchain.present(3, 0), "present answered " + fine);
        }
        for (int known : new int[] {VK_SUBOPTIMAL_KHR, VK_ERROR_OUT_OF_DATE_KHR}) {
            amd.presents = amd.acquires = known;
            assertEquals(known, swapchain.present(3, 0));
            assertEquals(known, swapchain.acquire(0, 0, 0, 0));
        }
        amd.acquires = VK_NOT_READY;
        assertEquals(VK_ERROR_OUT_OF_DATE_KHR, swapchain.acquire(0, 0, 0, 0), "a new one counts from the start");
        swapchain.close();
        assertNull(amd.holder);
    }

    @Test
    void aRefusedOneLeavesTheWindowFree() {
        amd.refuse = 0;
        assertThrows(FsrApi.Refusal.class, this::create);
        assertNull(amd.holder);
        assertEquals(0, amd.contexts);
    }

    /** Ending the context leaves AMD's swapchain on the window; only its own function ends it. */
    @Test
    void theWindowIsFreeOnceItIsClosed() {
        FsrSwapchain swapchain = create();
        assertEquals("amd", amd.holder);
        assertEquals(FakeAmd.AMDS, swapchain.handle());
        swapchain.close();
        assertNull(amd.holder);
        assertEquals(0, amd.contexts);
    }
}
