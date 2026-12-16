// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuCompute;
import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.lwjgl.vulkan.VK10.*;

/** The kernel that turns the world's depth and motion to the window's row order, on a GPU. */
final class FrameGenerationFeedTest {
    private static final int WIDTH = 20;
    private static final int HEIGHT = 12;

    @Test
    void theKernelCompiles() {
        MemoryUtil.memFree(GlslCompiler.compile("chimera_frame_inputs.csh", FrameGenerationFeed.SOURCE,
                Shaderc.shaderc_glsl_compute_shader, GlslCompiler.Settings.PLAIN));
    }

    @Test
    void rowsTurnOverAndMotionWithThem() {
        HeadlessVulkan.assumeEnabled();
        float[] depths = new float[WIDTH * HEIGHT];
        float[] moves = new float[WIDTH * HEIGHT * 2];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                depths[y * WIDTH + x] = (y * WIDTH + x + 1) / (float) (WIDTH * HEIGHT + 1);
                moves[(y * WIDTH + x) * 2] = x - 7.5F;
                moves[(y * WIDTH + x) * 2 + 1] = y + 0.25F;
            }
        }
        try (Gpu gpu = new Gpu()) {
            gpu.run(depths, moves);
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    int from = (HEIGHT - 1 - y) * WIDTH + x;
                    String at = "texel " + x + "," + y;
                    assertEquals(depths[from], gpu.depthOut.mapped.getFloat((y * WIDTH + x) * 4), 1e-6F, at);
                    assertEquals(moves[from * 2], half(gpu.motionOut, (y * WIDTH + x) * 2), at + " x");
                    assertEquals(-moves[from * 2 + 1], half(gpu.motionOut, (y * WIDTH + x) * 2 + 1),
                            at + " y, which points the other way down the window's rows");
                }
            }
        }
    }

    private static float half(HostBuffer buffer, int index) {
        return Float.float16ToFloat(buffer.mapped.getShort(index * 2));
    }

    private static final class Gpu implements AutoCloseable {
        private static final int SAMPLED = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        private static final int STORED = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        private final HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera frame inputs test",
                VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT);
        /** A depth-stencil image read through a depth view, as in game. */
        private final GpuImage worldDepth = new GpuImage(gpu, VK_FORMAT_D32_SFLOAT_S8_UINT, WIDTH, HEIGHT, SAMPLED,
                VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
        private final GpuImage worldMotion = new GpuImage(gpu, VK_FORMAT_R16G16_SFLOAT, WIDTH, HEIGHT, SAMPLED,
                VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
        private final GpuImage depth = new GpuImage(gpu, VK_FORMAT_R32_SFLOAT, WIDTH, HEIGHT, STORED,
                VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
        private final GpuImage motion = new GpuImage(gpu, VK_FORMAT_R16G16_SFLOAT, WIDTH, HEIGHT, STORED,
                VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
        private final HostBuffer depthIn = new HostBuffer(gpu, WIDTH * HEIGHT * 4L, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        private final HostBuffer motionIn = new HostBuffer(gpu, WIDTH * HEIGHT * 4L, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        final HostBuffer depthOut = new HostBuffer(gpu, WIDTH * HEIGHT * 4L, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        final HostBuffer motionOut = new HostBuffer(gpu, WIDTH * HEIGHT * 4L, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        private final GpuCompute kernel;

        Gpu() {
            ByteBuffer code = GlslCompiler.compile("chimera_frame_inputs.csh", FrameGenerationFeed.SOURCE,
                    Shaderc.shaderc_glsl_compute_shader, GlslCompiler.Settings.PLAIN);
            try {
                kernel = new GpuCompute(gpu, code, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                        VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
            } finally {
                MemoryUtil.memFree(code);
            }
            kernel.writeImage(0, worldDepth, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            kernel.writeImage(1, worldMotion, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            kernel.writeImage(2, depth, VK_IMAGE_LAYOUT_GENERAL);
            kernel.writeImage(3, motion, VK_IMAGE_LAYOUT_GENERAL);
        }

        void run(float[] depths, float[] moves) {
            for (int index = 0; index < depths.length; index++) depthIn.mapped.putFloat(index * 4, depths[index]);
            for (int index = 0; index < moves.length; index++) {
                motionIn.mapped.putShort(index * 2, Float.floatToFloat16(moves[index]));
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                upload(stack, command, worldDepth, depthIn);
                upload(stack, command, worldMotion, motionIn);
                depth.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
                motion.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
                kernel.dispatch(command, ComputeKernel.imageGroups(WIDTH), ComputeKernel.imageGroups(HEIGHT));
                download(stack, command, depth, depthOut);
                download(stack, command, motion, motionOut);
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
            }
        }

        private static void upload(MemoryStack stack, VkCommandBuffer command, GpuImage image, HostBuffer from) {
            image.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdCopyBufferToImage(command, from.buffer, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    image.region(stack));
            image.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }

        private static void download(MemoryStack stack, VkCommandBuffer command, GpuImage image, HostBuffer to) {
            image.transition(stack, command, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            vkCmdCopyImageToBuffer(command, image.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, to.buffer,
                    image.region(stack));
        }

        @Override
        public void close() {
            kernel.close();
            depthIn.close();
            motionIn.close();
            depthOut.close();
            motionOut.close();
            worldDepth.close();
            worldMotion.close();
            depth.close();
            motion.close();
            gpu.close();
        }
    }
}
