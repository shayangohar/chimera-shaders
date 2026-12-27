// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

/**
 * One vendor's frame generation on the game's device. It stands in for Vulkan's own swapchain calls, takes each world
 * frame's inputs, and shows the frames it makes between the game's. Every call comes from the render thread.
 */
public interface FrameGenerator {
    /** Whose it is. */
    FrameGenerationMethod method();

    /** vkCreateSwapchainKHR on an idle device, able to show generated frames where {@code generating}. */
    int createSwapchain(VkSwapchainCreateInfoKHR createInfo, long swapchainOut, boolean generating);

    /** Whether the swapchain made last shows generated frames. */
    boolean ready();

    void destroySwapchain(long swapchain);

    int swapchainImages(long swapchain, long countOut, long imagesOut);

    int acquire(long swapchain, long timeout, long semaphore, long fence, long indexOut);

    /** vkDeviceWaitIdle, once the frames it still holds are out. */
    int waitIdle();

    /** The layout the swapchain's image goes to {@link #present} in. */
    int presentLayout();

    /** The start of the game's frame, before its ticks. */
    void frameStart();

    /** Whether this frame, now drawing, still lacks its inputs. */
    boolean wantsInputs();

    /** The frame's camera and images, once, while {@code command} records it; null, or what went wrong. */
    String inputs(VkCommandBuffer command, FrameInputs inputs);

    /** Before the present: asks for {@code frames} generated ones if the frame has inputs; null, or the refusal. */
    String beforePresent(int frames);

    int present(long queue, long presentInfo);

    /** After the present: null, or the fault that rules generation out. */
    String afterPresent();

    /** The frames generated for each drawn one now; none while off. */
    int generating();

    /** The frames shown for each drawn one now. */
    int shown();

    /** Whether the last present showed a generated frame without a fault. */
    boolean showsGenerated();

    /** What keeps it from generating now, as F3 puts it, or null. */
    String blocked();

    /** Switches generation off, where it is on, once its frames are out. */
    void stop();
}
