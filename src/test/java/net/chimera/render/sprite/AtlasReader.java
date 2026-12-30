// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.chimera.render.ComputeKernel;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuDraw;
import net.chimera.testing.HeadlessHost;
import net.chimera.testing.HostBuffer;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Samples every level of an atlas in a compute and in a fragment shader, as a frame does, and compares what they saw
 * once the frame is done. Neither orders itself after the writes: the batch's own barriers have to.
 */
final class AtlasReader implements AutoCloseable {
    /** The first level, and the others below one another beside it. */
    private static final String SEEN = """
            layout(binding = 0) uniform sampler2D atlas;

            vec4 seen(ivec2 at) {
                int size = textureSize(atlas, 0).x;
                int level = 0;
                if (at.x >= size) {
                    at.x -= size;
                    for (level = 1; level < textureQueryLevels(atlas) - 1 && at.y >= size >> level; level++) {
                        at.y -= size >> level;
                    }
                }
                return max(at.x, at.y) < size >> level ? texelFetch(atlas, at, level) : vec4(0.0);
            }
            """;
    private static final String COMPUTE = """
            #version 450
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(std430, binding = 1) writeonly buffer Seen { uint texels[]; };
            """ + SEEN + """
            void main() {
                ivec2 at = ivec2(gl_GlobalInvocationID.xy);
                texels[at.y * int(gl_NumWorkGroups.x) * 8 + at.x] = packUnorm4x8(seen(at));
            }
            """;
    private static final String VERTEX = """
            #version 450
            void main() {
                gl_Position = vec4(gl_VertexIndex == 1 ? 3.0 : -1.0, gl_VertexIndex == 2 ? 3.0 : -1.0, 0.0, 1.0);
            }
            """;
    private static final String FRAGMENT = """
            #version 450
            layout(location = 0) out vec4 colour;
            """ + SEEN + """
            void main() {
                colour = seen(ivec2(gl_FragCoord.xy));
            }
            """;

    /** One frame in flight's results. */
    private final class Slot {
        final HostBuffer computed = new HostBuffer(host.gpu, bytes(), VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        final HostBuffer drawn = new HostBuffer(host.gpu, bytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        final GpuDraw target = new GpuDraw(host.gpu, width, size);
        final GpuDraw.Pipeline pipeline;
        /** What both should have seen; null when the frame read nothing. */
        int[] expected;

        Slot(VulkanImage atlas, ByteBuffer vertex, ByteBuffer fragment) {
            pipeline = target.pipeline(vertex, fragment, 4, new int[0], new int[0], false,
                    VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            pipeline.descriptors.writeView(0, atlas.getImageView(), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }

        void check() {
            if (expected == null) return;
            check(computed, "compute");
            check(drawn, "fragment");
            expected = null;
        }

        private void check(HostBuffer seen, String stage) {
            var texels = seen.mapped.asIntBuffer();
            for (int i = 0; i < expected.length; i++) {
                if (texels.get(i) == expected[i]) continue;
                assertEquals(Integer.toHexString(expected[i]), Integer.toHexString(texels.get(i)),
                        stage + " shader at " + i % width + ", " + i / width);
            }
            reads++;
        }
    }

    private final HeadlessHost host;
    private final int size;
    private final int width;
    private final Slot[] slots = new Slot[HeadlessHost.FRAMES];
    private final ComputeKernel kernel;
    private final HostBuffer corners;
    /** Frames compared so far, by stage. */
    int reads;

    AtlasReader(HeadlessHost host, VulkanImage atlas) {
        this.host = host;
        size = atlas.width;
        width = size + size / 2;
        kernel = ComputeKernel.create("atlas reader", COMPUTE,
                new int[] {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER}, 0);
        kernel.writeImageForAll(0, atlas.getImageView(), atlas.getSampler(), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        ByteBuffer vertex = compile("atlas reader.vsh", VERTEX, Shaderc.shaderc_glsl_vertex_shader);
        ByteBuffer fragment = compile("atlas reader.fsh", FRAGMENT, Shaderc.shaderc_glsl_fragment_shader);
        for (int i = 0; i < slots.length; i++) slots[i] = new Slot(atlas, vertex, fragment);
        MemoryUtil.memFree(vertex);
        MemoryUtil.memFree(fragment);
        corners = new HostBuffer(host.gpu, 12, VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        corners.mapped.asIntBuffer().put(new int[] {0, 1, 2});
    }

    private static ByteBuffer compile(String name, String source, int kind) {
        return GlslCompiler.compile(name, source, kind, GlslCompiler.Settings.OPTIMIZED);
    }

    private long bytes() {
        return (long) width * size * Integer.BYTES;
    }

    /** Compares the last frame of the slot that has come round, whose fence has signalled. */
    void check() {
        slots[Renderer.getCurrentFrame()].check();
    }

    /** Records both reads into the open recording; they should see {@code expected}, by level. */
    void read(int[][] expected) {
        Slot slot = slots[Renderer.getCurrentFrame()];
        slot.expected = laidOut(expected);
        kernel.writeBuffer(kernel.currentFrame(), 1, slot.computed.buffer, bytes());
        VkCommandBuffer commands = DeviceManager.getGraphicsQueue().getCommandBuffer().getHandle();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            kernel.bind(commands, stack, kernel.currentFrame(), values -> {});
            vkCmdDispatch(commands, width / 8, size / 8, 1);
            slot.target.begin(stack, commands, 0, 0, 0, 1);
            slot.pipeline.draw(stack, commands, corners, corners, 3, 1, 0, 0, 0);
            slot.target.end(commands);
            vkCmdCopyImageToBuffer(commands, slot.target.colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    slot.drawn.buffer, slot.target.colour.region(stack));
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_HOST_BIT, 0, VkMemoryBarrier.calloc(1, stack).sType$Default()
                            .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                            .dstAccessMask(VK_ACCESS_HOST_READ_BIT), null, null);
        }
    }

    /** The levels where the shaders put them. */
    private int[] laidOut(int[][] levels) {
        int[] laid = new int[width * size];
        int y = 0;
        for (int level = 0; level < levels.length; level++) {
            int across = size >> level;
            for (int row = 0; row < across; row++) {
                int to = (y + row) * width + (level == 0 ? 0 : size);
                System.arraycopy(levels[level], row * across, laid, to, across);
            }
            if (level > 0) y += across;
        }
        return laid;
    }

    /** Checks every frame still unchecked. */
    @Override
    public void close() {
        vkDeviceWaitIdle(host.gpu.device());
        try {
            for (Slot slot : slots) slot.check();
        } finally {
            kernel.close();
            corners.close();
            for (Slot slot : slots) {
                slot.target.close();
                slot.computed.close();
                slot.drawn.close();
            }
        }
    }
}
