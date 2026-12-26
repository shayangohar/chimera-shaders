// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuDraw;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.Arrays;
import java.util.Random;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

/** Surfaces with holes drawn at once, and for their depth before their colours, with the checks that tell the two. */
final class TerrainDepthDrawTest {
    private static final int SIZE = 256;
    private static final int TRIANGLES = 600;
    private static final String VERTEX = """
            #version 460
            layout(location = 0) in vec3 position;
            layout(location = 0) out vec3 local;
            layout(location = 1) flat out int surface;
            void main() {
                local = position;
                surface = gl_VertexIndex / 3;
                vec3 waved = position + 0.05 * sin(position.yzx * 9.0 + 907.77);
                gl_Position = vec4(waved.xy, waved.z * 1.5, 1.0 + waved.z);
                //wrong
            }
            """;
    private static final String FRAGMENT = """
            #version 460
            layout(location = 0) in vec3 local;
            layout(location = 1) flat in int surface;
            layout(location = 0) out vec4 colour;
            void main() {
                float alpha = sin(local.x * 40.0) * sin(local.y * 40.0) + 0.6;
                if (alpha < 0.1) discard;
                colour = vec4(fract(float(surface) * vec3(0.13, 0.37, 0.71)), 1.0);
            }
            """;

    /** What a draw leaves, and whether its last pipeline drew a pixel. */
    private record Result(int[] picture, boolean passed) {}

    /** Pipelines like those of the turns (DepthFirst), with a depth stage whose vertices are {@code vertex}'s. */
    private static final class Turns {
        private final HeadlessVulkan.Device gpu;
        private final GpuDraw target;
        private final GpuDraw.Pipeline once;
        private final GpuDraw.Pipeline depth;
        private final GpuDraw.Pipeline colours;
        private final GpuDraw.Pipeline checkDepth;
        private final GpuDraw.Pipeline checkColours;

        Turns(HeadlessVulkan.Device gpu, GpuDraw target, String vertex, String depthFragment) {
            this(gpu, target, vertex, depthFragment, false);
        }

        /** {@code blend} is for the colours alone, as the depth stage writes none. */
        Turns(HeadlessVulkan.Device gpu, GpuDraw target, String vertex, String depthFragment, boolean blend) {
            this.gpu = gpu;
            this.target = target;
            target.depthTest(VK_COMPARE_OP_LESS_OR_EQUAL, true);
            once = pipeline(target, VERTEX, FRAGMENT, blend);
            target.depthTest(VK_COMPARE_OP_LESS_OR_EQUAL, false);
            depth = pipeline(target, vertex, depthFragment, false);
            target.depthTest(VK_COMPARE_OP_EQUAL, true);
            colours = pipeline(target, VERTEX, FRAGMENT, blend);
            target.depthTest(VK_COMPARE_OP_LESS, false);
            checkDepth = pipeline(target, vertex, depthFragment, false);
            checkColours = pipeline(target, VERTEX, FRAGMENT, blend);
        }

        boolean givesOnePicture() {
            return Arrays.equals(draw(gpu, target, once).picture, draw(gpu, target, depth, colours).picture);
        }

        boolean depthPasses() {
            return !draw(gpu, target, once, checkDepth).passed;
        }

        boolean coloursPass() {
            return !draw(gpu, target, depth, checkColours).passed;
        }
    }

    private static String depthStage() {
        return TerrainDepthStage.of(VERTEX, FRAGMENT, BetweenStages.NONE, null, TerrainDepthDrawTest::compile);
    }

    @Test
    void depthFirstGivesThePictureOfOneDraw() {
        HeadlessVulkan.assumeEnabled();
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera depth first test", VK_QUEUE_GRAPHICS_BIT);
             GpuDraw target = new GpuDraw(gpu, SIZE, SIZE)) {
            Turns turns = new Turns(gpu, target, VERTEX, depthStage());
            long shown = Arrays.stream(draw(gpu, target, turns.once).picture).distinct().count();
            assertTrue(shown > 50, shown + " colours show");
            assertTrue(turns.givesOnePicture());
            assertTrue(turns.depthPasses() && turns.coloursPass(), "a false alarm");
        }
    }

    /** Of the enabled blends, only one that overwrites leaves out what lay behind. */
    @Test
    void anOverwritingBlendGivesThePictureOfOneDraw() {
        HeadlessVulkan.assumeEnabled();
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera depth blend test", VK_QUEUE_GRAPHICS_BIT);
             GpuDraw target = new GpuDraw(gpu, SIZE, SIZE)) {
            Turns unblended = new Turns(gpu, target, VERTEX, depthStage());
            target.blend(VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ZERO, VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ZERO);
            Turns overwriting = new Turns(gpu, target, VERTEX, depthStage(), true);
            assertTrue(overwriting.givesOnePicture());
            assertArrayEquals(draw(gpu, target, unblended.once).picture, draw(gpu, target, overwriting.once).picture);
            target.blend(VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ZERO);
            assertFalse(new Turns(gpu, target, VERTEX, depthStage(), true).givesOnePicture(), "an adding blend");
        }
    }

    /** Each way a driver could spoil the picture is found by at least one check. */
    @Test
    void theChecksFindADepthThatDiffers() {
        HeadlessVulkan.assumeEnabled();
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera depth check test", VK_QUEUE_GRAPHICS_BIT);
             GpuDraw target = new GpuDraw(gpu, SIZE, SIZE)) {
            Turns nearer = new Turns(gpu, target, wrong("gl_Position.z -= gl_Position.w * 2.4e-7;"), depthStage());
            assertFalse(nearer.givesOnePicture() || nearer.depthPasses(), "a hair nearer");
            Turns farther = new Turns(gpu, target, wrong("gl_Position.z += gl_Position.w * 2.4e-7;"), depthStage());
            assertFalse(farther.givesOnePicture() || farther.coloursPass(), "a hair farther");
            Turns moved = new Turns(gpu, target, wrong("gl_Position.x += gl_Position.w * 0.001;"), depthStage());
            assertFalse(moved.givesOnePicture() || moved.depthPasses() && moved.coloursPass(), "moved");
            Turns filled = new Turns(gpu, target, VERTEX, depthStage().replace("discard", ""));
            assertFalse(filled.givesOnePicture() || filled.depthPasses(), "without its holes");
        }
    }

    private static String wrong(String statement) {
        return VERTEX.replace("//wrong", statement);
    }

    private static byte[] compile(String source, int stage) {
        ByteBuffer code = GlslCompiler.compile("depth first", source, stage == PackDevice.STAGE_VERTEX
                ? Shaderc.shaderc_glsl_vertex_shader : Shaderc.shaderc_glsl_fragment_shader,
                GlslCompiler.Settings.OPTIMIZED);
        try {
            byte[] bytes = new byte[code.remaining()];
            code.get(bytes);
            return bytes;
        } finally {
            MemoryUtil.memFree(code);
        }
    }

    private static ByteBuffer module(String source, int stage) {
        byte[] code = compile(source, stage);
        return BufferUtils.createByteBuffer(code.length).put(code).flip();
    }

    private static GpuDraw.Pipeline pipeline(GpuDraw target, String vertex, String fragment, boolean blend) {
        return target.pipeline(module(vertex, PackDevice.STAGE_VERTEX), module(fragment, PackDevice.STAGE_FRAGMENT),
                12, new int[] {VK_FORMAT_R32G32B32_SFLOAT}, new int[] {0}, blend);
    }

    /** The same triangles with each of {@code pipelines} in turn. */
    private static Result draw(HeadlessVulkan.Device gpu, GpuDraw target, GpuDraw.Pipeline... pipelines) {
        try (HostBuffer vertices = new HostBuffer(gpu, TRIANGLES * 72L, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
             HostBuffer indices = new HostBuffer(gpu, TRIANGLES * 24L, VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
             HostBuffer pixels = new HostBuffer(gpu, SIZE * SIZE * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
             MemoryStack stack = MemoryStack.stackPush()) {
            Random random = new Random(7);
            for (int triangle = 0; triangle < TRIANGLES; triangle++) {
                float x = random.nextFloat() * 2 - 1;
                float y = random.nextFloat() * 2 - 1;
                for (int corner = 0; corner < 3; corner++) {
                    vertices.mapped.putFloat(x + random.nextFloat() * 0.5F).putFloat(y + random.nextFloat() * 0.5F)
                            .putFloat(0.05F + random.nextFloat() * 0.9F);
                }
                // both ways round, as back faces are culled
                for (int corner : new int[] {0, 1, 2, 0, 2, 1}) indices.mapped.putInt(triangle * 3 + corner);
            }
            LongBuffer pool = stack.mallocLong(1);
            ok(vkCreateQueryPool(gpu.device(), VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                    .queryType(VK_QUERY_TYPE_OCCLUSION).queryCount(1), null, pool));
            VkCommandBuffer command = gpu.begin();
            vkCmdResetQueryPool(command, pool.get(0), 0, 1);
            target.begin(stack, command, 0, 0, 0, 1);
            for (int i = 0; i < pipelines.length; i++) {
                if (i == pipelines.length - 1) vkCmdBeginQuery(command, pool.get(0), 0, 0);
                pipelines[i].draw(stack, command, vertices, indices, TRIANGLES * 6, 1, 0, 0, 0);
            }
            vkCmdEndQuery(command, pool.get(0), 0);
            target.end(command);
            vkCmdCopyImageToBuffer(command, target.colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, pixels.buffer,
                    target.colour.region(stack));
            HostBuffer.hostReads(stack, command);
            gpu.submitAndWait(stack);
            LongBuffer samples = stack.mallocLong(1);
            ok(vkGetQueryPoolResults(gpu.device(), pool.get(0), 0, 1, samples, Long.BYTES,
                    VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT));
            vkDestroyQueryPool(gpu.device(), pool.get(0), null);
            int[] picture = new int[SIZE * SIZE];
            pixels.mapped.clear().asIntBuffer().get(picture);
            return new Result(picture, samples.get(0) != 0);
        }
    }
}
