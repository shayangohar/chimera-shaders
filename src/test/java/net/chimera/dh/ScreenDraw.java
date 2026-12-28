// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuDraw;
import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;

import static org.lwjgl.vulkan.VK10.*;

/** Runs a shader of {@link ScreenPass} over made-up images. */
final class ScreenDraw implements AutoCloseable {
    /** What the shader reads, its first row at the top; {@code texels} are as many bits as the format's. */
    record Image(int format, int width, int height, int[] texels) {
        static Image depth(int width, int height, float[] depths) {
            int[] bits = new int[depths.length];
            for (int i = 0; i < bits.length; i++) bits[i] = Float.floatToRawIntBits(depths[i]);
            return new Image(VK_FORMAT_D32_SFLOAT, width, height, bits);
        }

        static Image plain(int width, int height, int colour) {
            int[] texels = new int[width * height];
            Arrays.fill(texels, colour);
            return new Image(VK_FORMAT_R8G8B8A8_UNORM, width, height, texels);
        }

        Image with(int[] others) {
            return new Image(format, width, height, others);
        }

        /** The same with its last row at the top. */
        Image turnedOver() {
            return new Image(format, width, height, ScreenDraw.turnedOver(width, texels));
        }
    }

    static int[] turnedOver(int width, int[] texels) {
        int[] turned = new int[texels.length];
        for (int i = 0; i < texels.length; i += width) {
            System.arraycopy(texels, i, turned, texels.length - width - i, width);
        }
        return turned;
    }

    private final HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("chimera-lod-screen", VK_QUEUE_GRAPHICS_BIT);
    private final List<AutoCloseable> memory = new ArrayList<>();
    private final Map<String, ByteBuffer> compiled = new HashMap<>();

    private HostBuffer host(int bytes, int usage) {
        HostBuffer buffer = new HostBuffer(gpu, bytes, usage);
        memory.add(buffer);
        return buffer;
    }

    private GpuImage upload(Image from) {
        int aspect = from.format == VK_FORMAT_D32_SFLOAT ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        GpuImage image = new GpuImage(gpu, from.format, from.width, from.height,
                VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, aspect, aspect);
        memory.add(image);
        HostBuffer staging = host(from.texels.length * 4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        staging.mapped.asIntBuffer().put(from.texels);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBuffer commands = gpu.begin();
            image.transition(stack, commands, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdCopyBufferToImage(commands, staging.buffer, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    image.region(stack));
            image.transition(stack, commands, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            gpu.submitAndWait(stack);
        }
        return image;
    }

    /**
     * What becomes of an image that is all {@code before}, its first row at the top.
     *
     * @param blend the factors of source and target colour, then of their alpha; none to replace what is there
     */
    int[] draw(String shader, Image before, int[] blend, int uniformBytes, LongConsumer uniforms, Image... read) {
        int width = before.width;
        int height = before.height;
        GpuDraw target = new GpuDraw(gpu, width, height, before.format);
        memory.add(target);
        target.depthTest(VK_COMPARE_OP_ALWAYS, true);
        if (blend.length > 0) target.blend(blend);
        HostBuffer block = host(uniformBytes, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        uniforms.accept(MemoryUtil.memAddress(block.mapped));
        HostBuffer indices = host(12, VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        for (int i = 0; i < 3; i++) indices.mapped.putInt(i * 4, i);
        HostBuffer result = host(width * height * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        int[] types = new int[read.length + 1];
        Arrays.fill(types, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
        types[0] = VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
        ByteBuffer vertex = compile("screen.vsh", Shaderc.shaderc_glsl_vertex_shader);
        ByteBuffer fragment = compile(shader + ".fsh", Shaderc.shaderc_glsl_fragment_shader);
        GpuDraw.Pipeline pipeline = target.pipeline(vertex, fragment, 0, new int[0], new int[0], blend.length > 0,
                types);
        pipeline.descriptors.writeBuffer(0, block);
        for (int i = 0; i < read.length; i++) {
            // as LodAntiAliasing's own images are read
            pipeline.descriptors.writeImage(i + 1, upload(read[i]), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    read[i].format == VK_FORMAT_A2B10G10R10_UNORM_PACK32);
        }
        int plain = before.texels[0];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBuffer commands = gpu.begin();
            target.begin(stack, commands, (plain & 255) / 255F, (plain >> 8 & 255) / 255F,
                    (plain >> 16 & 255) / 255F, 1);
            pipeline.draw(stack, commands, indices, indices, 3, 1, 0, 0, 0);
            target.end(commands);
            vkCmdCopyImageToBuffer(commands, target.colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, result.buffer,
                    target.colour.region(stack));
            HostBuffer.hostReads(stack, commands);
            gpu.submitAndWait(stack);
        }
        int[] texels = new int[width * height];
        result.mapped.asIntBuffer().get(texels);
        return texels;
    }

    private ByteBuffer compile(String name, int kind) {
        return compiled.computeIfAbsent(name, each -> GlslCompiler.compile(each, LodShaders.source(each), kind,
                GlslCompiler.Settings.OPTIMIZED));
    }

    @Override
    public void close() {
        for (AutoCloseable held : memory.reversed()) {
            try {
                held.close();
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        }
        compiled.values().forEach(MemoryUtil::memFree);
        gpu.close();
    }
}
