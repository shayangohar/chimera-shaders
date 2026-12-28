// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.lwjgl.vulkan.VK10.*;

import java.nio.ByteBuffer;
import java.util.List;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.chimera.testing.GpuQuad;
import net.chimera.testing.HeadlessVulkan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

/** A pack's converted terrain stage draws the block batches mods write themselves. */
final class BatchTerrainStageTest {
    /** EXTENDED_BLOCK as Vulkan reads it. */
    private static final GpuQuad.Layout LAYOUT = new GpuQuad.Layout(52,
            new int[] {VK_FORMAT_R32G32B32_SFLOAT, VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R32G32_SFLOAT,
                    VK_FORMAT_R16G16_SINT, VK_FORMAT_R8G8B8A8_SNORM, VK_FORMAT_R16G16B16A16_UINT,
                    VK_FORMAT_R32G32_SFLOAT, VK_FORMAT_R8G8B8A8_SNORM},
            new int[] {0, 12, 16, 24, 28, 32, 40, 48});

    @AfterAll
    static void closeDevice() {
        GpuQuad.closeDevice();
    }

    @Test
    void everyTerrainStageDrawsBatches() {
        assertEquals(LAYOUT.stride(), ChimeraVertexFormats.EXTENDED_BLOCK.getVertexSize());
        for (String stage : InstancedTerrainStageTest.stages()) {
            String batch = BatchTerrainStage.of(stage);
            assertFalse(batch.contains("gl_InstanceIndex"), "no section to place");
            MemoryUtil.memFree(compiled(batch));
        }
    }

    @Test
    void anotherStageIsRefused() {
        assertThrows(IllegalStateException.class, () -> BatchTerrainStage.of("#version 450\nvoid main() {}\n"));
    }

    /** The pack reads each value the batch was written with, and Iris's for what a batch has none of. */
    @Test
    void thePackReadsTheBatchsOwnValues() {
        HeadlessVulkan.assumeEnabled();
        assertColour(0xFF0000, drawn("vec3(1.0, 0.0, 0.0)", 1.5F, 3.5F), "where it was written");
        assertColour(0x000000, drawn("vec3(1.0, 0.0, 0.0)", -1.5F, 1.5F), "and nowhere else");
        assertColour(0x336699, drawn("chimeraColorValue().rgb"), "colour");
        assertColour(0x408000, drawn("chimeraTexCoord0Value().xyz"), "texture coordinate");
        assertColour(0x804000, drawn("vec3(chimeraMidTexCoordValue(), 0.0)"), "texture centre");
        assertColour(0x50F000, drawn("vec3(chimeraTexCoord1Value().xy / 255.0, 0.0)"), "block and sky light");
        assertColour(0x8080FF, drawn("chimeraNormalValue() * 0.5 + 0.5"), "normal");
        assertColour(0xFF8080, drawn("chimeraTangentValue().xyz * 0.5 + 0.5"), "tangent");
        assertColour(0xFFFFFF, drawn("vec3(equal(vec3(chimeraMcEntityValue().x, chimeraMidBlockValue().w,"
                + " chimeraTangentValue().w), vec3(-1.0)))"), "no block, Iris's emission, handedness");
        // at the corner (1, 3), wrapped to a signed byte as Iris packs it
        assertColour(0xFF00FF, drawn("vec3(chimeraMidBlockValue().x == -32.0 || chimeraMidBlockValue().x == -96.0,"
                + " 0.0, chimeraMidBlockValue().z == 32.0)"), "offset to the block's centre");
    }

    private static int drawn(String shown) {
        return drawn(shown, 1.5F, 3.5F);
    }

    private static int drawn(String shown, float x, float y) {
        String vertex = BatchTerrainStage.of("#version 460\n" + GlslVertexPreambles.MODERN_TERRAIN_VERTEX_PREAMBLE + """
                layout(location = 0) out vec3 shown;
                void main() {
                    shown = %s;
                    gl_Position = vec4(chimeraWorldPosition().xy / 8.0, 0.5, 1.0);
                }
                """.formatted(shown));
        return GpuQuad.colourAt(x, y, compiled(vertex), LAYOUT, vertices -> {
            for (int corner = 0; corner < 4; corner++) corner(vertices, corner);
        }, List.of());
    }

    /** A face of the block at (1, 3, 0) that looks along z, with its texture's u along x. */
    private static void corner(ByteBuffer vertices, int corner) {
        int at = corner * LAYOUT.stride();
        vertices.putFloat(at, corner == 1 || corner == 2 ? 2 : 1).putFloat(at + 4, corner > 1 ? 4 : 3);
        vertices.putInt(at + 12, 0xFF996633);
        vertices.putFloat(at + 16, 0.25F).putFloat(at + 20, 0.5F);
        vertices.putShort(at + 24, (short) 80).putShort(at + 26, (short) 240);
        vertices.put(at + 30, (byte) 127);
        vertices.putFloat(at + 40, 0.5F).putFloat(at + 44, 0.25F);
        vertices.put(at + 48, (byte) 127).put(at + 51, (byte) -127);
    }

    /** To within a step of rounding. */
    private static void assertColour(int expected, int actual, String message) {
        for (int shift = 0; shift < 24; shift += 8) {
            assertEquals(expected >> shift & 0xFF, actual >> shift & 0xFF, 1,
                    message + " " + Integer.toHexString(actual));
        }
    }

    private static ByteBuffer compiled(String source) {
        return GlslCompiler.compile("batch", source, Shaderc.shaderc_glsl_vertex_shader,
                GlslCompiler.Settings.OPTIMIZED);
    }
}
