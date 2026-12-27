// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkQueueFamilyProperties;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

import static org.lwjgl.vulkan.VK10.VK_QUEUE_COMPUTE_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_TRUE;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceQueueFamilyProperties;

/**
 * The queues AMD's frame generation needs beside the game's, each a queue nothing else uses: one to compose and
 * present on, one to acquire images on, and one for compute.
 */
record FsrQueues(Slot present, Slot acquire, Slot compute) {
    private static final int EVERYTHING = VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT;

    /** A queue family: its VkQueueFlags, its queues, how many of them the game makes, and if it presents. */
    record Family(int flags, int queues, int taken, boolean presents) {}

    /** One queue of the device. */
    record Slot(int family, int index) {
        long of(FsrGame game) {
            return game.queue(family, index);
        }
    }

    /** Hands out each family's spare queues once. */
    private static final class Spare {
        private final List<Family> families;
        private final int[] used;

        Spare(List<Family> families) {
            this.families = families;
            this.used = families.stream().mapToInt(Family::taken).toArray();
        }

        /** The first spare queue of a family that fits the first of {@code wishes} any does, or null. */
        @SafeVarargs
        final Slot take(Predicate<Family>... wishes) {
            for (Predicate<Family> wish : wishes) {
                for (int family = 0; family < used.length; family++) {
                    if (used[family] < families.get(family).queues() && wish.test(families.get(family))) {
                        return new Slot(family, used[family]++);
                    }
                }
            }
            return null;
        }
    }

    /**
     * Queues from what the game leaves of {@code families}, or null where one is missing. A present queue that also
     * draws lets AMD compose there; with any other it composes on the game's queue. The acquire queue does no work.
     */
    static FsrQueues pick(List<Family> families) {
        Spare spare = new Spare(families);
        Slot present = spare.take(family -> family.presents() && (family.flags() & EVERYTHING) == EVERYTHING,
                family -> family.presents() && (family.flags() & (EVERYTHING | VK_QUEUE_TRANSFER_BIT)) != 0);
        Slot compute = spare.take(family -> (family.flags() & EVERYTHING) == VK_QUEUE_COMPUTE_BIT,
                family -> (family.flags() & VK_QUEUE_COMPUTE_BIT) != 0);
        Slot acquire = spare.take(family -> (family.flags() & EVERYTHING) == VK_QUEUE_COMPUTE_BIT,
                family -> (family.flags() & (EVERYTHING | VK_QUEUE_TRANSFER_BIT)) != 0);
        return present == null || compute == null || acquire == null ? null : new FsrQueues(present, acquire, compute);
    }

    /** {@link #pick} for the device {@code info} makes on {@code physical}, to present on {@code surface}. */
    static FsrQueues pick(VkPhysicalDevice physical, VkDeviceCreateInfo info, long surface) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            vkGetPhysicalDeviceQueueFamilyProperties(physical, count, null);
            VkQueueFamilyProperties.Buffer offered = VkQueueFamilyProperties.malloc(count.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(physical, count, offered);
            int[] taken = new int[count.get(0)];
            VkDeviceQueueCreateInfo.Buffer game = info.pQueueCreateInfos();
            for (int made = 0; game != null && made < game.remaining(); made++) {
                taken[game.get(made).queueFamilyIndex()] = game.get(made).queueCount();
            }
            List<Family> families = new ArrayList<>();
            IntBuffer presents = stack.mallocInt(1);
            for (int family = 0; family < taken.length; family++) {
                KHRSurface.vkGetPhysicalDeviceSurfaceSupportKHR(physical, family, surface, presents);
                families.add(new Family(offered.get(family).queueFlags(), offered.get(family).queueCount(),
                        taken[family], presents.get(0) == VK_TRUE));
            }
            return pick(families);
        }
    }

    /** {@code game}, the queues VulkanMod asks for, and these; on {@code stack}, which must outlast vkCreateDevice. */
    VkDeviceQueueCreateInfo.Buffer with(VkDeviceQueueCreateInfo.Buffer game, MemoryStack stack) {
        List<Slot> slots = List.of(present, acquire, compute);
        int[] added = slots.stream().mapToInt(Slot::family).distinct().filter(family -> {
            for (int made = 0; made < game.remaining(); made++) {
                if (game.get(made).queueFamilyIndex() == family) return false;
            }
            return true;
        }).toArray();
        VkDeviceQueueCreateInfo.Buffer all = VkDeviceQueueCreateInfo.calloc(game.remaining() + added.length, stack);
        for (int index = 0; index < all.remaining(); index++) {
            boolean games = index < game.remaining();
            if (games) all.put(index, game.get(index));
            else all.get(index).sType$Default().queueFamilyIndex(added[index - game.remaining()]);
            int family = all.get(index).queueFamilyIndex();
            int own = games ? game.get(index).queueCount() : 0;
            int more = (int) slots.stream().filter(slot -> slot.family() == family).count();
            FloatBuffer priorities = stack.mallocFloat(own + more);
            for (int queue = 0; queue < own + more; queue++) {
                priorities.put(queue, queue < own ? game.get(index).pQueuePriorities().get(queue) : 1.0F);
            }
            all.get(index).pQueuePriorities(priorities);
        }
        return all;
    }

    @Override
    public String toString() {
        String[] names = {"present", "acquire", "compute"};
        List<Slot> slots = List.of(present, acquire, compute);
        return String.join(", ", Arrays.stream(new int[] {0, 1, 2}).mapToObj(slot -> names[slot] + " family "
                + slots.get(slot).family() + " queue " + slots.get(slot).index()).toList());
    }
}
