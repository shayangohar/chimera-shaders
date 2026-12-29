// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.chimera.render.ComputeKernel;
import net.chimera.render.GrownBuffer;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.memory.UniformBuffer;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;

import static org.lwjgl.vulkan.VK10.*;

/** Samples every level of an atlas, as a frame's draws do, with nothing of its own to make the writes visible. */
final class AtlasReader implements AutoCloseable {
    private static final String SOURCE = """
            #version 450
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(binding = 0) uniform sampler2D atlas;
            layout(std430, binding = 1) buffer Sum { vec4 sum; };

            void main() {
                vec4 seen = vec4(0.0);
                for (int level = 0; level < 5; level++) {
                    seen += texelFetch(atlas, ivec2(gl_GlobalInvocationID.xy) >> level, level);
                }
                if (seen.r > 100.0) sum = seen;
            }
            """;
    private final ComputeKernel kernel = ComputeKernel.create("atlas reader", SOURCE,
            new int[] {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER}, 0);
    private final UniformBuffer sum = GrownBuffer.fixed(16, true);
    private final int groups;

    AtlasReader(VulkanImage atlas) {
        groups = atlas.width / 8;
        kernel.writeImageForAll(0, atlas.getImageView(), atlas.getSampler(), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        kernel.writeBufferForAll(1, sum.getId(), 16);
    }

    void read() {
        VkCommandBuffer commands = DeviceManager.getGraphicsQueue().getCommandBuffer().getHandle();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // for the sum alone; the atlas has only what the batch left it with
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, VkMemoryBarrier.calloc(1, stack).sType$Default()
                            .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_WRITE_BIT),
                    null, null);
            kernel.bind(commands, stack, kernel.currentFrame(), values -> {});
            vkCmdDispatch(commands, groups, groups, 1);
        }
    }

    @Override
    public void close() {
        kernel.close();
        sum.freeBuffer();
    }
}
