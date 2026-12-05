// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;

import static org.lwjgl.vulkan.VK10.*;

/**
 * One DLSS frame from the pack's image to the window, as milestone 2 runs it: history reset, no jitter, no
 * motion. NGX's passes are opaque to Chimera, so the barriers around them cover every stage.
 */
public final class DlssUpscale {
    /** Display-ready colour (LDR), motion vectors at the render size, standard depth with far at 1. */
    public static final int FEATURE_FLAGS = DlssFeature.FLAG_LOW_RES_MOTION_VECTORS;

    private DlssUpscale() {}

    /**
     * Records DLSS into {@code command}, outside any render pass. The inputs must be sampled images in
     * SHADER_READ_ONLY_OPTIMAL. {@code output}, a storage image in {@code outputLayout}, ends there too, ready to
     * sample, even when DLSS fails; the failure throws once the commands are recorded.
     */
    public static void record(VkCommandBuffer command, DlssFeature feature, DlssFeature.Image colour,
            DlssFeature.Image depth, DlssFeature.Image motion, DlssFeature.Image output, int outputLayout) {
        int result;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // earlier writes visible to NGX, and the output's earlier reads done before NGX writes it
            barrier(stack, command, output, outputLayout, VK_IMAGE_LAYOUT_GENERAL);
            try {
                result = feature.evaluate(command, new DlssFeature.Frame(colour, depth, motion, output, 0, 0, 1, 1,
                        true));
            } finally {
                // the output sampled for the resolve, and the inputs' next writes after NGX's reads
                barrier(stack, command, output, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
        }
        Ngx.check("DLSS evaluate", result);
    }

    private static void barrier(MemoryStack stack, VkCommandBuffer command, DlssFeature.Image output, int from,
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
