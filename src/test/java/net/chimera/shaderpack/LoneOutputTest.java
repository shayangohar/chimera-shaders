// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuDraw;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

/** A world program with one output still writes it when the pack has a {@code fragColor} of its own (LBR-Enhanced). */
final class LoneOutputTest {
    private static final int SIZE = 16;
    private static final String WATER_VERTEX = """
            #version 130
            void main() { gl_Position = ftransform(); }
            """;
    /** As LBR-Enhanced's water ends: a local colour, then the one target. */
    private static final String WATER_FRAGMENT = """
            #version 130
            void main() {
                vec4 fragColor;
                fragColor.rgb = vec3(0.0, 1.0, 0.0);
                fragColor.a = 0.5;
                /* DRAWBUFFERS:7 */
                gl_FragData[0] = fragColor;
            }
            """;
    /** The whole picture, in place of the terrain vertex stage. */
    private static final String COVER = """
            #version 460
            layout(location = 0) in vec2 corner;
            void main() { gl_Position = vec4(corner, 0.5, 1.0); }
            """;

    @Test
    void aLocalOfThePacksDoesNotHideTheOutput() {
        String water = water();
        assertTrue(water.contains("out vec4 fragColor_;") && water.contains("fragColor_ = fragColor;"), water);
        assertEquals("""
                        #version 450
                        layout(location = 0) out vec4 fragColor_;
                        void main() { vec4 fragColor = vec4(1.0); fragColor_ = fragColor; }
                        """,
                FragmentConverter.convertModernGeometryOutputs("""
                        #version 450
                        out vec4 colour;
                        void main() { vec4 fragColor = vec4(1.0); colour = fragColor; }
                        """));
        assertEquals("void main() { vec4 fragColor = vec4(1.0); other = fragColor; }",
                GlslTokenRewriter.rewriteSingleOutput(
                        "void main() { vec4 fragColor = vec4(1.0); gl_FragColor = fragColor; }", "other"));
    }

    /** Half of green over red, as the translucent layer blends; a hidden output leaves the red. */
    @Test
    void waterWithItsOwnFragColorDraws() {
        HeadlessVulkan.assumeEnabled();
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera lone output test", VK_QUEUE_GRAPHICS_BIT);
             GpuDraw target = new GpuDraw(gpu, SIZE, SIZE);
             HostBuffer uniforms = new HostBuffer(gpu, 1024, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
             HostBuffer vertices = new HostBuffer(gpu, 24, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
             HostBuffer indices = new HostBuffer(gpu, 12, VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
             HostBuffer pixels = new HostBuffer(gpu, SIZE * SIZE * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
             MemoryStack stack = MemoryStack.stackPush()) {
            MemoryUtil.memSet(uniforms.mapped, 0);
            for (float corner : new float[] {-1, -1, 3, -1, -1, 3}) vertices.mapped.putFloat(corner);
            for (int index = 0; index < 3; index++) indices.mapped.putInt(index);
            GpuDraw.Pipeline pipeline = target.pipeline(
                    compile(COVER, Shaderc.shaderc_glsl_vertex_shader),
                    compile(water(), Shaderc.shaderc_glsl_fragment_shader), 8, new int[] {VK_FORMAT_R32G32_SFLOAT},
                    new int[] {0}, true, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
                    VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
            for (int binding = 0; binding < 3; binding++) pipeline.descriptors.writeBuffer(binding, uniforms);
            VkCommandBuffer command = gpu.begin();
            target.begin(stack, command, 1, 0, 0, 1);
            pipeline.draw(stack, command, vertices, indices, 3, 1, 0, 0, 0);
            target.end(command);
            vkCmdCopyImageToBuffer(command, target.colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    pixels.buffer, target.colour.region(stack));
            HostBuffer.hostReads(stack, command);
            gpu.submitAndWait(stack);
            int middle = (SIZE / 2 * SIZE + SIZE / 2) * 4;
            assertEquals(128, pixels.mapped.get(middle) & 0xFF, 1, "the scene behind");
            assertEquals(128, pixels.mapped.get(middle + 1) & 0xFF, 1, "the water");
        }
    }

    private static String water() {
        PackProgramPlan plan = PackPlanBuilder.build(new PackProgram("gbuffers_water", WATER_FRAGMENT, null,
                WATER_VERTEX, null), null);
        assertTrue(plan.executable() && plan.convertedFragment() != null, plan.deviations().toString());
        assertEquals(List.of(7), plan.geometryOutputPlan().targetSlots());
        return plan.convertedFragment();
    }

    private static ByteBuffer compile(String source, int kind) {
        return GlslCompiler.compile("lone output", source, kind, GlslCompiler.Settings.OPTIMIZED);
    }
}
