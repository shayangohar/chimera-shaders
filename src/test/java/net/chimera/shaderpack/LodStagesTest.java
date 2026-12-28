// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuQuad;
import net.chimera.testing.HeadlessVulkan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.shaderc.Shaderc;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a pack's LOD program reads, on the GPU, from one of Distant Horizons' quad records. */
final class LodStagesTest {
    private static final int MATERIAL = 12;

    @AfterAll
    static void closeDevice() {
        GpuQuad.closeDevice();
    }

    @Test
    void aPackReadsAQuadAsIrisGivesIt() {
        HeadlessVulkan.assumeEnabled();
        assertColour(0xFF0000, drawn("vec3(1.0, 0.0, 0.0)", 1.5F, 3.5F), "where it lies beside the camera");
        assertColour(0x000000, drawn("vec3(1.0, 0.0, 0.0)", -1.5F, 1.5F), "and nowhere else");
        assertColour(0x336699, drawn("gl_Color.rgb"), "colour, unlit");
        assertColour(0x808080, drawn("vec3(gl_Color.a)"), "alpha");
        // Iris's (level + 0.5) / 16, block then sky, with or without the light map's matrix
        assertColour(light(5, 14), drawn("vec3((gl_TextureMatrix[1] * gl_MultiTexCoord1).xy, 0.0)"), "light");
        assertColour(light(5, 14), drawn("vec3(gl_MultiTexCoord2.xy, 0.0)"), "light under OptiFine's name");
        assertColour(0x8080FF, drawn("gl_Normal * 0.5 + 0.5"), "south");
        assertColour(0xFFFFFF, drawn("vec3(equal(ivec3(dhMaterialId, DH_BLOCK_WATER, 0), ivec3(%d, 12, 0)))"
                .formatted(MATERIAL)), "material");
        assertColour(0xFFFFFF, drawn("vec3(gl_MultiTexCoord0 == vec4(0.0, 0.0, 0.0, 1.0))"), "no texture");
        assertColour(0xFFFFFF, drawn("vec3(mc_Entity == vec4(0.0, 0.0, 0.0, 1.0), at_midBlock == ivec3(0),"
                + " gl_MultiTexCoord3.w == 1.0)"), "what nothing feeds");
        assertColour(0xFFFFFF, drawn("vec3(length(at_tangent.xyz) == 1.0, dot(at_tangent.xyz, gl_Normal) == 0.0,"
                + " at_tangent.w)"), "a tangent to the face");
    }

    /** Iris's LODs draw with Distant Horizons' projection and the camera's view, a shadow's with the light's. */
    @Test
    void matricesAreTheLodsOwn() {
        String read = """
                uniform mat4 dhProjection;
                vec4 a(vec4 v) { return gl_ModelViewProjectionMatrix * v; }
                vec4 b(vec4 v) { return gl_ProjectionMatrix * gl_ModelViewMatrix * v + ftransform(); }
                """;
        assertEquals("""
                uniform mat4 gbufferModelView;
                uniform mat4 dhProjection;
                vec4 a(vec4 v) { return (dhProjection * gbufferModelView) * v; }
                vec4 b(vec4 v) { return dhProjection * gbufferModelView * v \
                + (dhProjection * gbufferModelView * gl_Vertex); }
                """, LodStages.served(read, true, false));
        String shadow = LodStages.served(read, true, true);
        assertTrue(shadow.contains("return (shadowProjection * shadowModelView) * v;"), shadow);
        assertTrue(shadow.contains("uniform mat4 shadowProjection;\nuniform mat4 shadowModelView;\n"), shadow);
        assertTrue(LodStages.served("vec3 n() { return gl_NormalMatrix * gl_Normal; }", false, false)
                .contains("return mat3(" + UniformRegistry.NORMAL_MATRIX + ") * "));
    }

    /** Iris 1.8.14 has no such functions, and Noble and Sundial Lite call them. */
    @Test
    void aPackThatAsksForTexturesIsToldThereAreNone() {
        String served = LodStages.served("#version 330\nvoid main() { if (dh_hasTexture()) c = dh_sampleTexture(); }\n",
                false, false);
        assertTrue(served.contains("bool dh_hasTexture() { return false; }")
                && served.contains("vec4 dh_sampleTexture() {"), served);
        assertFalse(LodStages.served("void main() { }", false, false).contains("dh_"));
    }

    @Test
    void anotherStageIsRefused() {
        assertThrows(IllegalStateException.class, () -> LodStages.drawn("#version 460\nvoid main() {}\n", 1));
    }

    /**
     * Water on a wide column: Iris's format has its surface at the top of the block, from where some packs lower it
     * themselves. Its sides fade as a grass block's do, whose foot is dirt.
     */
    @Test
    void aFluidFillsItsBlockAndASideFades() {
        HeadlessVulkan.assumeEnabled();
        // four blocks wide and one high from (8, 0, 0), the surface half a block down
        Consumer<ByteBuffer> side = quad -> quad.putInt(0, 2).putInt(4, 0).putInt(8, 1 | 1 << 16)
                .putInt(12, 0x80FF0000).putInt(16, 0x800000FF).putInt(20, 0x80808080).putInt(24, 12 << 24)
                .putInt(28, 14 | 5 << 4 | 3 << 8 | 2 << 16);
        assertColour(0xFFFFFF, drawn("vec3(1.0)", 2.5F, 3.9F, side), "the surface is not lowered");
        assertColour(0x000000, drawn("vec3(1.0)", 2.5F, 4.1F, side), "nothing above it");
        assertColour(0xFFFFFF, drawn("vec3(1.0)", -0.9F, 3.3F, side), "as wide as its column");
        assertColour(0x9F0060, drawn("gl_Color.rgb", 0.5F, 3.3F, side), "three eighths of the way up");
    }

    /** dh_generic's: a cloud or a part of a beam, lit as its group is and without the shades of its faces. */
    @Test
    void aBoxIsReadAsIrisGivesIt() {
        HeadlessVulkan.assumeEnabled();
        // the south face of the second box, from (1, 0.5, 2) and two blocks a side
        int south = 24 + 3 * 4;
        Consumer<ByteBuffer> boxes = data -> data.putFloat(32, 10).putFloat(36, 0.5F).putFloat(40, 2)
                .putInt(44, 0x80996633).putFloat(48, 2).putFloat(52, 2).putFloat(56, 2).putInt(60, MATERIAL);
        for (float[] at : new float[][] {{1.5F, 4.5F}, {2.9F, 5.4F}, {1.1F, 3.6F}}) {
            assertColour(0x336699, box("gl_Color.rgb", at[0], at[1], boxes, south), "colour, unshaded");
        }
        assertColour(0x000000, box("vec3(1.0)", 3.1F, 4.5F, boxes, south), "past its side");
        assertColour(0x000000, box("vec3(1.0)", 1.5F, 3.4F, boxes, south), "below it");
        assertColour(light(9, 15), box("vec3(gl_MultiTexCoord1.xy, 0.0)", 1.5F, 4.5F, boxes, south), "its group's");
        assertColour(0x8080FF, box("gl_Normal * 0.5 + 0.5", 1.5F, 4.5F, boxes, south), "south");
        assertColour(0x000000, box("vec3(1.0)", 1.5F, 4.5F, boxes, 24 + 2 * 4), "its north side is turned away");
        assertColour(0xFFFFFF, box("vec3(dhMaterialId == %d, gl_Vertex.z == 4.0, gl_Color.a < 0.51)"
                .formatted(MATERIAL), 1.5F, 4.5F, boxes, south), "material, depth and alpha");
    }

    private static int light(int block, int sky) {
        return Math.round((block + 0.5F) / 16 * 255) << 16 | Math.round((sky + 0.5F) / 16 * 255) << 8;
    }

    private static int drawn(String shown) {
        return drawn(shown, 1.5F, 3.5F);
    }

    private static int drawn(String shown, float x, float y) {
        return drawn(shown, x, y, LodStagesTest::southFace);
    }

    private static int drawn(String shown, float x, float y, Consumer<ByteBuffer> quad) {
        return picture(LodStages.drawn(converted(shown), 1), x, y, quad, origins -> origins.putFloat(16, -9)
                .putFloat(20, 3));
    }

    /** From the vertex {@code first} on, as a draw's vertexOffset has it. */
    private static int box(String shown, float x, float y, Consumer<ByteBuffer> boxes, int first) {
        String stage = LodStages.drawnAsBoxes(converted(shown), 1).replace("gl_VertexIndex", "(gl_VertexIndex + "
                + first + ")");
        return picture(stage, x, y, boxes, origins -> origins.putFloat(16, -9).putFloat(20, 3)
                .putFloat(28, 9 | 15 << 4));
    }

    private static String converted(String shown) {
        String vertex = """
                #version 330 compatibility
                in vec4 mc_Entity;
                in vec4 at_tangent;
                in ivec3 at_midBlock;
                out vec3 shown;
                void main() {
                    shown = %s;
                    gl_Position = vec4(gl_Vertex.xy / 8.0, 0.5, 1.0);
                }
                """.formatted(shown.replace("DH_BLOCK_WATER", "12"));
        return TerrainVertexBridge.convertModernTerrainVertexOrThrow(LodStages.served(vertex, true, false), null,
                "#version 330 compatibility\nin vec3 shown;\n", LodStages.PREAMBLE, null, false, false, false).source();
    }

    private static int picture(String stage, float x, float y, Consumer<ByteBuffer> records,
                               Consumer<ByteBuffer> origins) {
        ByteBuffer module = GlslCompiler.compile("lod", stage, Shaderc.shaderc_glsl_vertex_shader,
                GlslCompiler.Settings.OPTIMIZED);
        return GpuQuad.colourAt(x, y, module, new GpuQuad.Layout(4, new int[0], new int[0]), corners -> { },
                List.of(records, models -> { }, origins));
    }

    /** The south side of the block at (10, 0, 0), one block wide and high. */
    private static void southFace(ByteBuffer quad) {
        int colour = 0x80996633;
        quad.putInt(0, 10).putInt(4, 0).putInt(8, 1 | 1 << 16).putInt(12, colour);
        quad.putInt(16, colour).putInt(20, 0).putInt(24, MATERIAL << 24).putInt(28, 14 | 5 << 4 | 3 << 8);
    }

    /** To within a step of rounding. */
    private static void assertColour(int expected, int actual, String message) {
        for (int shift = 0; shift < 24; shift += 8) {
            assertEquals(expected >> shift & 0xFF, actual >> shift & 0xFF, 1,
                    message + " " + Integer.toHexString(actual));
        }
    }
}
