// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * Makes and destroys VulkanMod's swapchains through Streamline, loading or unloading Frame Generation's plugin
 * only between one swapchain's end and the next: a plugin's swapchain crashes the driver once the plugin is gone.
 * Generation stops ahead of every change, as NVIDIA asks before a resize.
 */
final class GenerationSwapchain {
    /** Streamline's swapchain calls on one device. */
    interface Calls {
        /** vkCreateSwapchainKHR; the Vulkan result. */
        int create(long createInfo, long swapchainOut);

        void destroy(long swapchain);

        /** Switches generation off, where it is on. */
        void stop();

        /** Loads or unloads the plugin; the sl::Result. */
        int setLoaded(boolean loaded);
    }

    /** Streamline starts with every plugin it was asked for loaded. */
    private boolean loaded = true;
    /** The old swapchain destroyed ahead of VulkanMod, which destroys it after making the new one. */
    private long destroyedEarly;

    /** VulkanMod's vkCreateSwapchainKHR, on an idle device; a plugin change ends the old swapchain first. */
    int create(Calls calls, VkSwapchainCreateInfoKHR createInfo, long swapchainOut, boolean wantLoaded) {
        calls.stop();
        if (wantLoaded != loaded) {
            long old = createInfo.oldSwapchain();
            if (old != NULL) {
                calls.destroy(old);
                destroyedEarly = old;
                createInfo.oldSwapchain(NULL);
            }
            if (calls.setLoaded(wantLoaded) == Streamline.OK) loaded = wantLoaded;
        }
        return calls.create(createInfo.address(), swapchainOut);
    }

    /** VulkanMod's vkDestroySwapchainKHR; one already destroyed here is skipped, even if its handle is in use again. */
    void destroy(Calls calls, long swapchain) {
        if (swapchain != NULL && swapchain == destroyedEarly) {
            destroyedEarly = NULL;
            return;
        }
        calls.stop();
        calls.destroy(swapchain);
    }

    /** Whether the plugin owns the swapchain made last. */
    boolean loaded() {
        return loaded;
    }
}
