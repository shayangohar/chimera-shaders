// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VkDevice;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.vulkan.VK10.vkDeviceWaitIdle;
import static org.lwjgl.vulkan.VK10.vkGetDeviceQueue;

/**
 * The game's Vulkan as AMD's frame generation meets it: its device, the queue it draws and presents on, and Vulkan's
 * own swapchain calls, which AMD's take the place of. A window holds one swapchain at a time, whoever made it.
 */
public interface FsrGame {
    long device();

    long physicalDevice();

    long queue();

    /** {@link #queue}'s family. */
    int family();

    /** A queue the device was made with for AMD. */
    long queue(int family, int index);

    int createSwapchain(long createInfo, long swapchainOut);

    void destroySwapchain(long swapchain);

    int images(long swapchain, long countOut, long imagesOut);

    int acquire(long swapchain, long timeout, long semaphore, long fence, long indexOut);

    int present(long queue, long presentInfo);

    int waitIdle();

    /** Its graphics card and driver, for the log. */
    String card();

    /** The device as AMD's library takes it. */
    FsrApi.Device library();

    /** On a real device. */
    static FsrGame of(VkDevice device, long queue, int family) {
        return new OnDevice(device, queue, family);
    }

    /** Vulkan's own calls. */
    record OnDevice(VkDevice vulkan, long queue, int family) implements FsrGame {
        @Override
        public long device() {
            return vulkan.address();
        }

        @Override
        public long physicalDevice() {
            return vulkan.getPhysicalDevice().address();
        }

        @Override
        public long queue(int ofFamily, int index) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer found = stack.mallocPointer(1);
                vkGetDeviceQueue(vulkan, ofFamily, index, found);
                return found.get(0);
            }
        }

        @Override
        public int createSwapchain(long createInfo, long swapchainOut) {
            return KHRSwapchain.nvkCreateSwapchainKHR(vulkan, createInfo, NULL, swapchainOut);
        }

        @Override
        public void destroySwapchain(long swapchain) {
            KHRSwapchain.vkDestroySwapchainKHR(vulkan, swapchain, null);
        }

        @Override
        public int images(long swapchain, long countOut, long imagesOut) {
            return KHRSwapchain.nvkGetSwapchainImagesKHR(vulkan, swapchain, countOut, imagesOut);
        }

        @Override
        public int acquire(long swapchain, long timeout, long semaphore, long fence, long indexOut) {
            return KHRSwapchain.nvkAcquireNextImageKHR(vulkan, swapchain, timeout, semaphore, fence, indexOut);
        }

        @Override
        public int present(long onQueue, long presentInfo) {
            return JNI.callPPI(onQueue, presentInfo, vulkan.getCapabilities().vkQueuePresentKHR);
        }

        @Override
        public int waitIdle() {
            return vkDeviceWaitIdle(vulkan);
        }

        @Override
        public String card() {
            return FsrReport.card(vulkan.getPhysicalDevice());
        }

        @Override
        public FsrApi.Device library() {
            return FsrApi.Device.of(vulkan);
        }
    }
}
