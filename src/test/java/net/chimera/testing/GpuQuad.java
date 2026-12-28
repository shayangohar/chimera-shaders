// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing;

import static org.lwjgl.vulkan.VK10.*;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import net.chimera.render.shader.GlslCompiler;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;

/** One quad drawn by a vertex stage that writes the colour to show at location 0, to read what the stage saw. */
public final class GpuQuad {
    private static final int SIZE = 64;
    private static final String FRAGMENT = """
            #version 460
            layout(location = 0) in vec3 shown;
            layout(location = 0) out vec4 colour;
            void main() {
                colour = vec4(shown, 1.0);
            }
            """;

    /** A vertex layout, its inputs in location order. */
    public record Layout(int stride, int[] formats, int[] offsets) {
    }

    private record Stored(List<HostBuffer> buffers) implements AutoCloseable {
        static Stored of(HeadlessVulkan.Device gpu, List<Consumer<ByteBuffer>> records) {
            Stored stored = new Stored(new ArrayList<>());
            for (Consumer<ByteBuffer> each : records) {
                HostBuffer buffer = new HostBuffer(gpu, 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
                stored.buffers.add(buffer);
                MemoryUtil.memSet(buffer.mapped, 0);
                each.accept(buffer.mapped);
            }
            return stored;
        }

        int[] types() {
            int[] types = new int[1 + buffers.size()];
            Arrays.fill(types, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
            types[0] = VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            return types;
        }

        @Override
        public void close() {
            buffers.forEach(HostBuffer::close);
        }
    }

    /** For every picture of a test class: NVIDIA's driver can crash when many devices come and go. */
    private static HeadlessVulkan.Device gpu;

    private GpuQuad() {
    }

    /** For after a class's last picture. */
    public static void closeDevice() {
        if (gpu != null) gpu.close();
        gpu = null;
    }

    /**
     * The colour at a point of a picture 16 across, its middle at 0. Binding 0 holds zeroed uniforms and the bindings
     * after it a storage buffer for each of {@code records}; the draw's first instance is 1.
     */
    public static int colourAt(float x, float y, ByteBuffer vertexStage, Layout layout, Consumer<ByteBuffer> corners,
                               List<Consumer<ByteBuffer>> records) {
        if (gpu == null) gpu = new HeadlessVulkan.Device("Chimera quad test", VK_QUEUE_GRAPHICS_BIT);
        try (GpuDraw target = new GpuDraw(gpu, SIZE, SIZE);
             HostBuffer view = new HostBuffer(gpu, 160, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
             HostBuffer vertices = new HostBuffer(gpu, 4 * layout.stride(), VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
             HostBuffer indices = new HostBuffer(gpu, 6 * 4, VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
             HostBuffer pixels = new HostBuffer(gpu, SIZE * SIZE * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
             Stored stored = Stored.of(gpu, records)) {
            for (HostBuffer each : List.of(view, vertices)) MemoryUtil.memSet(each.mapped, 0);
            corners.accept(vertices.mapped);
            for (int index : new int[] {0, 1, 2, 0, 2, 3}) indices.mapped.putInt(index);
            var pipeline = target.pipeline(vertexStage, GlslCompiler.compile("quad", FRAGMENT,
                            Shaderc.shaderc_glsl_fragment_shader, GlslCompiler.Settings.OPTIMIZED), layout.stride(),
                    layout.formats(), layout.offsets(), false, stored.types());
            pipeline.descriptors.writeBuffer(0, view);
            for (int i = 0; i < stored.buffers().size(); i++) {
                pipeline.descriptors.writeBuffer(1 + i, stored.buffers().get(i));
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                target.begin(stack, command, 0, 0, 0, 1);
                pipeline.draw(stack, command, vertices, indices, 6, 1, 0, 0, 1);
                target.end(command);
                vkCmdCopyImageToBuffer(command, target.colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        pixels.buffer, target.colour.region(stack));
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
            }
            int at = ((int) ((8 - y) * SIZE / 16) * SIZE + (int) ((x + 8) * SIZE / 16)) * 4;
            return (pixels.mapped.get(at) & 0xFF) << 16 | (pixels.mapped.get(at + 1) & 0xFF) << 8
                    | pixels.mapped.get(at + 2) & 0xFF;
        }
    }
}
