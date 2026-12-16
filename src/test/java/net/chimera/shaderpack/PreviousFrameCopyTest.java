// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.render.shader.GlslCompiler;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The copy runs a vertex stage at last frame's time and leaves what the stage outputs to the stage itself. */
final class PreviousFrameCopyTest {
    private static final String STAGE = """
            #version 460
            layout(binding = 2) uniform Values {
                float frameTimeCounter;
                vec3 cameraPosition;
            };
            layout(location = 0) in vec3 Position;
            layout(location = 0) out vec3 normal;
            layout(location = 1) out vec2 sway[2];
            float wave = frameTimeCounter * 2.0;
            const float SPEED = 3.0;
            vec3 swayed(vec3 position) {
                float frameTimeCounter = 0.5;
                return position + vec3(sin(wave + position.x) * frameTimeCounter, 0.0, 0.0);
            }
            void chimeraUnjitteredMain() {
                normal = vec3(0.0, 1.0, 0.0);
                sway[1] = vec2(wave);
                gl_Position = vec4(swayed(Position + cameraPosition) * SPEED, 1.0);
                gl_PointSize = 1.0;
            }
            void main() {
                chimeraUnjitteredMain();
            }
            """;

    @Test
    void theCopyReadsLastFramesTimeAndWritesOnlyItsOwn() {
        String copied = PreviousFrameCopy.copy(STAGE, "previousTime");
        assertTrue(copied.contains("float wave_chimeraPrevious = previousTime * 2.0;"), copied);
        assertTrue(copied.contains("vec3 normal_chimeraPrevious;"), "an output's private stand-in");
        assertTrue(copied.contains("vec2 sway_chimeraPrevious[2];"), "with its array size");
        assertTrue(copied.contains("void chimeraUnjitteredMain_chimeraPrevious() {\n"
                + "    normal_chimeraPrevious = vec3(0.0, 1.0, 0.0);\n"
                + "    sway_chimeraPrevious[1] = vec2(wave_chimeraPrevious);\n"
                + "    chimeraPreviousPosition = vec4(swayed_chimeraPrevious(Position + cameraPosition) * SPEED,"
                + " 1.0);\n"
                + "    chimeraPreviousPointSize = 1.0;\n"), copied);
        assertTrue(copied.contains("float frameTimeCounter = 0.5;\n    return position"
                + " + vec3(sin(wave_chimeraPrevious + position.x) * frameTimeCounter"), "a local keeps its own");
        assertTrue(copied.contains("void chimeraUnjitteredMain() {\n    normal = vec3(0.0, 1.0, 0.0);\n"
                + "    sway[1] = vec2(wave);\n    gl_Position = vec4(swayed(Position + cameraPosition) * SPEED, 1.0);"),
                "the stage itself is as it was");
        assertEquals(1, count(copied, "void main()"), "main isn't copied");
        compile(copied + "\n");
    }

    @Test
    void theCopyRunsAfterTheAuthoredMain() {
        String copied = PreviousFrameCopy.copy(STAGE, "previousTime")
                .replace("    chimeraUnjitteredMain();\n", "    chimeraUnjitteredMain();\n    "
                        + PreviousFrameCopy.entry("chimeraUnjitteredMain") + "();\n");
        compile(copied);
    }

    @Test
    void onlyAReadOfTheTimeAnimates() {
        assertTrue(PreviousFrameCopy.animates(STAGE));
        assertFalse(PreviousFrameCopy.animates(STAGE.replace("float wave = frameTimeCounter * 2.0;",
                "float wave = 1.0;")), "a declaration and a local of the same name");
        assertFalse(PreviousFrameCopy.animates("#version 460\nvoid main() {}\n"));
        assertFalse(PreviousFrameCopy.animates(STAGE.replace("float wave = frameTimeCounter * 2.0;",
                "float wave = 1.0;\nfloat unused() { return frameTimeCounter; }")), "main never reaches it");
    }

    @Test
    void aStageThatWouldWriteTwiceIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> PreviousFrameCopy.copy(STAGE.replace(
                "gl_PointSize = 1.0;", "gl_ClipDistance[0] = 1.0;"), "previousTime"), "no stand-in");
        assertThrows(IllegalArgumentException.class, () -> PreviousFrameCopy.copy(STAGE.replace(
                "gl_PointSize = 1.0;", "imageStore(written, ivec2(0), vec4(1.0));"), "previousTime"));
        String buffered = STAGE.replace("layout(location = 0) in vec3 Position;",
                "layout(location = 0) in vec3 Position;\nlayout(std430, binding = 3) buffer Counts { uint seen; };")
                .replace("gl_PointSize = 1.0;", "seen += 1u;");
        assertThrows(IllegalArgumentException.class, () -> PreviousFrameCopy.copy(buffered, "previousTime"));
        assertThrows(IllegalArgumentException.class, () -> PreviousFrameCopy.copy(STAGE.replace(
                "const float SPEED = 3.0;", "struct Leaf { float bend; } leaf;"), "previousTime"));
        assertThrows(IllegalArgumentException.class, () -> PreviousFrameCopy.copy(STAGE.replace(
                "layout(location = 0) out vec3 normal;", "out Shading { vec3 normal; };"), "previousTime"),
                "an output block's members would take the copy's writes");
    }

    @Test
    void aReadOnlyBufferIsShared() {
        String read = STAGE.replace("layout(location = 0) in vec3 Position;",
                "layout(location = 0) in vec3 Position;\n"
                        + "layout(std430, binding = 3) readonly buffer Winds { float gust; };")
                .replace("gl_PointSize = 1.0;", "gl_PointSize = gust;");
        assertTrue(PreviousFrameCopy.copy(read, "previousTime").contains("chimeraPreviousPointSize = gust;"));
    }

    private static int count(String text, String part) {
        int count = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + 1)) count++;
        return count;
    }

    private static void compile(String source) {
        String withTime = source.replace("#version 460\n",
                "#version 460\nlayout(binding = 4) uniform Previous { float previousTime; };\n");
        MemoryUtil.memFree(GlslCompiler.compile("copy", withTime, Shaderc.shaderc_glsl_vertex_shader,
                GlslCompiler.Settings.OPTIMIZED));
    }
}
