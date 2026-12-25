// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.upscale;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;

import static org.lwjgl.vulkan.VK10.*;

/** One upscaled frame. The upscalers' own passes are opaque, so the barriers cover every stage. */
public final class UpscalePass {
    private UpscalePass() {}

    /**
     * Records {@code upscaler} into {@code command}, outside any render pass. The inputs must be sampled images in
     * SHADER_READ_ONLY_OPTIMAL. The output, a storage image in {@code outputLayout}, ends in
     * SHADER_READ_ONLY_OPTIMAL even when the upscaler fails, which throws once the commands are recorded.
     */
    public static void record(VkCommandBuffer command, UpscaleInstance upscaler, UpscaleFrame frame,
            int outputLayout) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // earlier writes visible to the upscaler, and the output's earlier reads done before it writes
            barrier(stack, command, frame.output(), outputLayout, VK_IMAGE_LAYOUT_GENERAL);
            try {
                upscaler.evaluate(command, frame);
            } finally {
                // the output sampled for the resolve, and the inputs' next writes after its reads
                barrier(stack, command, frame.output(), VK_IMAGE_LAYOUT_GENERAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
        }
    }

    private static void barrier(MemoryStack stack, VkCommandBuffer command, UpscaleFrame.Image output, int from,
            int to) {
        int access = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0,
                VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
                        .dstAccessMask(access),
                null,
                VkImageMemoryBarrier.calloc(1, stack).sType$Default().oldLayout(from).newLayout(to)
                        .srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT).dstAccessMask(access)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .image(output.image())
                        .subresourceRange(range -> range.aspectMask(output.aspect()).levelCount(1).layerCount(1)));
    }
}
