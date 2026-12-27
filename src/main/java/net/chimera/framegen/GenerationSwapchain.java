// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * Makes and destroys VulkanMod's swapchains through a generator, loading or unloading what generates only between one
 * swapchain's end and the next: the swapchain of Streamline's plugin crashes the driver once the plugin is gone.
 * Generation stops ahead of every change, as NVIDIA asks before a resize.
 */
public final class GenerationSwapchain {
    /** A generator's swapchain calls on one device. */
    public interface Calls {
        /** vkCreateSwapchainKHR; the Vulkan result. */
        int create(long createInfo, long swapchainOut);

        void destroy(long swapchain);

        /** Switches generation off, where it is on. */
        void stop();

        /** Loads or unloads what generates; zero when done. */
        int setLoaded(boolean loaded);

        /** Whether a swapchain that generates must end before the next is made, plugin change or not. */
        default boolean endsFirst() {
            return false;
        }
    }

    /** Streamline starts with every plugin it was asked for loaded. */
    private boolean loaded = true;
    /** The old swapchain destroyed ahead of VulkanMod, which destroys it after making the new one. */
    private long destroyedEarly;

    GenerationSwapchain() {}

    /** For a generator that starts {@code loaded}, or not. */
    public GenerationSwapchain(boolean loaded) {
        this.loaded = loaded;
    }

    /** VulkanMod's vkCreateSwapchainKHR, on an idle device; a plugin change ends the old swapchain first. */
    public int create(Calls calls, VkSwapchainCreateInfoKHR createInfo, long swapchainOut, boolean wantLoaded) {
        calls.stop();
        if (wantLoaded != loaded || loaded && calls.endsFirst()) {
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
    public void destroy(Calls calls, long swapchain) {
        if (swapchain != NULL && swapchain == destroyedEarly) {
            destroyedEarly = NULL;
            return;
        }
        calls.stop();
        calls.destroy(swapchain);
    }

    /** Whether the plugin owns the swapchain made last. */
    public boolean loaded() {
        return loaded;
    }
}
