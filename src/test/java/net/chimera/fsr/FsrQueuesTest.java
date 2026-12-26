// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.fsr.FsrQueues.Family;
import net.chimera.fsr.FsrQueues.Slot;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** AMD's swapchain gets queues nothing else uses, on the families real drivers have. */
final class FsrQueuesTest {
    /** VkQueueFlags. */
    private static final int GRAPHICS = 0b111;
    private static final int COMPUTE = 0b110;
    private static final int TRANSFER = 0b100;

    /** The families of a Radeon's Windows driver 26.6.1, with a queue taken from each of the first three. */
    @Test
    void aRadeonPresentsFromItsGraphicsFamily() {
        FsrQueues queues = FsrQueues.pick(List.of(new Family(GRAPHICS, 8, 1, true), new Family(COMPUTE, 4, 1, true),
                new Family(TRANSFER, 1, 1, false), new Family(1 << 6, 1, 0, false)));
        assertEquals(new FsrQueues(new Slot(0, 1), new Slot(1, 2), new Slot(1, 1)), queues);
    }

    /** An older driver's one graphics queue is the game's, so AMD composes there and presents from compute. */
    @Test
    void oneGraphicsQueueLeavesComputeToPresent() {
        FsrQueues queues = FsrQueues.pick(List.of(new Family(GRAPHICS, 1, 1, true), new Family(COMPUTE, 4, 0, true)));
        assertEquals(new FsrQueues(new Slot(1, 0), new Slot(1, 2), new Slot(1, 1)), queues);
    }

    /** A card with every kind in one family shares it out, and one queue short is no use. */
    @Test
    void everyQueueIsItsOwn() {
        assertEquals(new FsrQueues(new Slot(0, 1), new Slot(0, 3), new Slot(0, 2)),
                FsrQueues.pick(List.of(new Family(GRAPHICS, 4, 1, true))));
        assertNull(FsrQueues.pick(List.of(new Family(GRAPHICS, 3, 1, true))));
        assertNull(FsrQueues.pick(List.of(new Family(GRAPHICS, 1, 1, true), new Family(COMPUTE, 8, 0, false))),
                "nothing else presents");
    }

    /** The game's queues keep their places and priorities, and a family new to the device is added. */
    @Test
    void theGamesQueuesStayFirst() {
        FsrQueues queues = new FsrQueues(new Slot(0, 1), new Slot(2, 0), new Slot(2, 1));
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDeviceQueueCreateInfo.Buffer game = VkDeviceQueueCreateInfo.calloc(2, stack);
            game.get(0).sType$Default().queueFamilyIndex(0).pQueuePriorities(stack.floats(0.5F));
            game.get(1).sType$Default().queueFamilyIndex(1).pQueuePriorities(stack.floats(1));
            VkDeviceQueueCreateInfo.Buffer all = queues.with(game, stack);
            assertEquals(3, all.remaining());
            assertEquals(List.of(0, 1, 2), all.stream().map(VkDeviceQueueCreateInfo::queueFamilyIndex).toList());
            assertEquals(List.of(2, 1, 2), all.stream().map(VkDeviceQueueCreateInfo::queueCount).toList());
            assertEquals(0.5F, all.get(0).pQueuePriorities().get(0));
            assertEquals(1, game.get(0).queueCount(), "the game's own request is as it was, for a plain device");
        }
    }
}
