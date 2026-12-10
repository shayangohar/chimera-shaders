// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.Locale;

import static org.lwjgl.vulkan.VK10.VK_ACCESS_COLOR_ATTACHMENT_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_STORAGE_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdDispatch;

/**
 * Frame Generation's interface mask, taken from the output's alpha: once the camera's overlays are drawn the
 * frame's alpha is zeroed, the interface leaves its opacity there, and at the frame's end that alpha is the mask.
 */
final class FrameGenerationMask implements AutoCloseable {
    static final String CLEAR = String.format(Locale.ROOT, """
            #version 450
            layout(local_size_x = %d, local_size_y = %d) in;

            layout(binding = 0, rgba8) uniform image2D frame;
            layout(binding = 1, rgba8) uniform writeonly image2D before;

            void main() {
                ivec2 texel = ivec2(gl_GlobalInvocationID.xy);
                if (any(greaterThanEqual(texel, imageSize(frame)))) return;
                vec4 colour = imageLoad(frame, texel);
                imageStore(before, texel, colour);
                imageStore(frame, texel, vec4(colour.rgb, 0.0));
            }
            """, ComputeKernel.IMAGE_GROUP, ComputeKernel.IMAGE_GROUP);
    static final String READ = String.format(Locale.ROOT, """
            #version 450
            layout(local_size_x = %d, local_size_y = %d) in;

            layout(binding = 0) uniform sampler2D frame;
            layout(binding = 1, r16f) uniform writeonly image2D mask;

            void main() {
                ivec2 texel = ivec2(gl_GlobalInvocationID.xy);
                if (any(greaterThanEqual(texel, imageSize(mask)))) return;
                imageStore(mask, texel, vec4(texelFetch(frame, texel, 0).a));
            }
            """, ComputeKernel.IMAGE_GROUP, ComputeKernel.IMAGE_GROUP);
    private static final int STORED = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;

    private ComputeKernel clear;
    private ComputeKernel read;
    private VulkanImage mask;
    /** Whether this frame's descriptors are written; a set already bound can't be written again. */
    private boolean written;

    void beginFrame() {
        written = false;
    }

    /**
     * Copies {@code frame} into {@code before} and zeroes the frame's alpha, outside any render pass; the frame
     * ends as a colour attachment and the copy sampled. More than once a frame, for the same two images.
     */
    void clear(MemoryStack stack, VkCommandBuffer command, VulkanImage frame, VulkanImage before) {
        if (clear == null) {
            clear = ComputeKernel.create("chimera_frame_before_interface.csh", CLEAR,
                    new int[] {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE}, 0);
        }
        // all that can throw comes first: a frame left in GENERAL can't be bound again
        ComputeKernel.FrameSlot slot = clear.currentFrame();
        if (!written) {
            clear.writeImage(slot, 0, frame.getImageView(), 0L, VK_IMAGE_LAYOUT_GENERAL);
            clear.writeImage(slot, 1, before.getImageView(), 0L, VK_IMAGE_LAYOUT_GENERAL);
            written = true;
        }
        // VulkanMod's transitionImageLayout has no case for GENERAL and throws
        VulkanImage.transitionLayout(stack, command, frame, frame.getCurrentLayout(), VK_IMAGE_LAYOUT_GENERAL,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
        VulkanImage.transitionLayout(stack, command, before, before.getCurrentLayout(), VK_IMAGE_LAYOUT_GENERAL,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_SHADER_READ_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
        dispatch(stack, command, clear, slot, frame.width, frame.height);
        VulkanImage.transitionLayout(stack, command, frame, VK_IMAGE_LAYOUT_GENERAL,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_ACCESS_SHADER_WRITE_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
        sampled(stack, command, before);
    }

    /** The mask of {@code frame}'s alpha, which is sampled through {@code sampler}; ends sampled itself. */
    VulkanImage read(MemoryStack stack, VkCommandBuffer command, VulkanImage frame, long sampler) {
        if (read == null) {
            read = ComputeKernel.create("chimera_frame_interface.csh", READ,
                    new int[] {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE}, 0);
        }
        if (mask == null || mask.width != frame.width || mask.height != frame.height) {
            // Streamline knows no one-channel 8-bit normalised Vulkan format
            VulkanImage made = VulkanImage.builder(frame.width, frame.height).setFormat(VK_FORMAT_R16_SFLOAT)
                    .setUsage(STORED).createVulkanImage();
            if (mask != null) mask.free();
            mask = made;
        }
        ComputeKernel.FrameSlot slot = read.currentFrame();
        read.writeImage(slot, 0, frame.getImageView(), sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        read.writeImage(slot, 1, mask.getImageView(), 0L, VK_IMAGE_LAYOUT_GENERAL);
        VulkanImage.transitionLayout(stack, command, mask, mask.getCurrentLayout(), VK_IMAGE_LAYOUT_GENERAL,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_SHADER_READ_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
        dispatch(stack, command, read, slot, frame.width, frame.height);
        sampled(stack, command, mask);
        return mask;
    }

    static void dispatch(MemoryStack stack, VkCommandBuffer command, ComputeKernel kernel,
            ComputeKernel.FrameSlot slot, int width, int height) {
        PackVulkanBarriers.beforeCompute(command, stack);
        kernel.bind(command, stack, slot, block -> {});
        vkCmdDispatch(command, ComputeKernel.imageGroups(width), ComputeKernel.imageGroups(height), 1);
    }

    /** Ends a kernel's write to {@code written}, which is sampled from here. */
    static void sampled(MemoryStack stack, VkCommandBuffer command, VulkanImage written) {
        VulkanImage.transitionLayout(stack, command, written, VK_IMAGE_LAYOUT_GENERAL,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_ACCESS_SHADER_WRITE_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_SHADER_READ_BIT);
    }

    /** Frees the mask once no frame uses it; the next frame remakes it. */
    void cleanUp() {
        if (mask != null) mask.free();
        mask = null;
    }

    @Override
    public void close() {
        cleanUp();
        if (clear != null) clear.close();
        if (read != null) read.close();
        clear = null;
        read = null;
    }
}
