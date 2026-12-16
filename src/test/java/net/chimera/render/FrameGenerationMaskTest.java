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

/** The two kernels behind Frame Generation's interface mask, on a GPU. */
final class FrameGenerationMaskTest {
    private static final int WIDTH = 20;
    private static final int HEIGHT = 12;
    private static final int TEXELS = WIDTH * HEIGHT;
    private static final int USAGE = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
            | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;

    @Test
    void theKernelsCompile() {
        MemoryUtil.memFree(compile("chimera_frame_before_interface.csh", FrameGenerationMask.CLEAR));
        MemoryUtil.memFree(compile("chimera_frame_interface.csh", FrameGenerationMask.READ));
    }

    /**
     * The frame is copied as it stands and keeps its colour, but its alpha goes; what the interface then leaves in
     * the alpha comes back as the mask.
     */
    @Test
    void theFrameLosesItsAlphaAndTheMaskReadsWhatIsDrawnAfter() {
        HeadlessVulkan.assumeEnabled();
        try (Gpu gpu = new Gpu()) {
            // the world's frame, opaque as the world leaves it
            for (int texel = 0; texel < TEXELS; texel++) {
                gpu.in.mapped.put(texel * 4, (byte) texel).put(texel * 4 + 1, (byte) (texel * 3))
                        .put(texel * 4 + 2, (byte) (255 - texel)).put(texel * 4 + 3, (byte) 255);
            }
            gpu.clear();
            for (int texel = 0; texel < TEXELS; texel++) {
                for (int channel = 0; channel < 4; channel++) {
                    int index = texel * 4 + channel;
                    String at = "texel " + texel + " channel " + channel;
                    assertEquals(gpu.in.mapped.get(index), gpu.before.mapped.get(index), "the copy, " + at);
                    assertEquals(channel == 3 ? 0 : gpu.in.mapped.get(index), gpu.frameOut.mapped.get(index),
                            "the frame, " + at);
                }
            }
            // the interface drawn over it: opaque here, half there, nothing elsewhere
            for (int texel = 0; texel < TEXELS; texel++) {
                gpu.in.mapped.put(texel * 4 + 3, (byte) (texel % 3 == 0 ? 255 : texel % 3 == 1 ? 128 : 0));
            }
            gpu.read();
            for (int texel = 0; texel < TEXELS; texel++) {
                float drawn = (gpu.in.mapped.get(texel * 4 + 3) & 0xFF) / 255.0F;
                assertEquals(drawn, Float.float16ToFloat(gpu.maskOut.mapped.getShort(texel * 2)), 1e-3F,
                        "mask texel " + texel);
            }
        }
    }

    private static ByteBuffer compile(String name, String source) {
        return GlslCompiler.compile(name, source, Shaderc.shaderc_glsl_compute_shader, GlslCompiler.Settings.PLAIN);
    }

    private static final class Gpu implements AutoCloseable {
        private final HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera interface mask test",
                VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT);
        private final GpuImage frame = image(VK_FORMAT_R8G8B8A8_UNORM);
        private final GpuImage copy = image(VK_FORMAT_R8G8B8A8_UNORM);
        private final GpuImage mask = image(VK_FORMAT_R16_SFLOAT);
        final HostBuffer in = new HostBuffer(gpu, TEXELS * 4L, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        final HostBuffer frameOut = new HostBuffer(gpu, TEXELS * 4L, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        final HostBuffer before = new HostBuffer(gpu, TEXELS * 4L, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        final HostBuffer maskOut = new HostBuffer(gpu, TEXELS * 2L, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        private final GpuCompute clear;
        private final GpuCompute read;

        Gpu() {
            clear = kernel("chimera_frame_before_interface.csh", FrameGenerationMask.CLEAR,
                    VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
            clear.writeImage(0, frame, VK_IMAGE_LAYOUT_GENERAL);
            clear.writeImage(1, copy, VK_IMAGE_LAYOUT_GENERAL);
            read = kernel("chimera_frame_interface.csh", FrameGenerationMask.READ,
                    VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            read.writeImage(0, frame, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            read.writeImage(1, mask, VK_IMAGE_LAYOUT_GENERAL);
        }

        private GpuImage image(int format) {
            return new GpuImage(gpu, format, WIDTH, HEIGHT, USAGE, VK_IMAGE_ASPECT_COLOR_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT);
        }

        private GpuCompute kernel(String name, String source, int first) {
            ByteBuffer code = compile(name, source);
            try {
                return new GpuCompute(gpu, code, first, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
            } finally {
                MemoryUtil.memFree(code);
            }
        }

        /** Uploads the frame, runs the first kernel, and reads the frame and its copy back. */
        void clear() {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                upload(stack, command, VK_IMAGE_LAYOUT_GENERAL);
                copy.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
                clear.dispatch(command, ComputeKernel.imageGroups(WIDTH), ComputeKernel.imageGroups(HEIGHT));
                download(stack, command, frame, frameOut);
                download(stack, command, copy, before);
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
            }
        }

        /** Uploads the frame again, as the interface left it, and reads its mask back. */
        void read() {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                upload(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                mask.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
                read.dispatch(command, ComputeKernel.imageGroups(WIDTH), ComputeKernel.imageGroups(HEIGHT));
                download(stack, command, mask, maskOut);
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
            }
        }

        private void upload(MemoryStack stack, VkCommandBuffer command, int layout) {
            frame.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdCopyBufferToImage(command, in.buffer, frame.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    frame.region(stack));
            frame.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, layout);
        }

        private static void download(MemoryStack stack, VkCommandBuffer command, GpuImage image, HostBuffer to) {
            image.transition(stack, command, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            vkCmdCopyImageToBuffer(command, image.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, to.buffer,
                    image.region(stack));
        }

        @Override
        public void close() {
            clear.close();
            read.close();
            in.close();
            frameOut.close();
            before.close();
            maskOut.close();
            frame.close();
            copy.close();
            mask.close();
            gpu.close();
        }
    }
}
