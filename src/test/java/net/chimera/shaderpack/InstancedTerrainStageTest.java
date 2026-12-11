// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import net.chimera.flywheel.InstancedStages;
import net.chimera.render.shader.GlslCompiler;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

/** A pack's converted terrain stage draws Flywheel's block geometry, fed by globals in place of a terrain vertex. */
final class InstancedTerrainStageTest {
    /** A converted stage's body, reading every helper the preamble gives it. */
    private static final String LEGACY_BODY = """
            layout(location = 0) out vec4 lmcoord;
            layout(location = 1) out vec2 entity;

            void main() {
                gl_Position = chimeraFtransform();
                lmcoord = chimeraTexCoord0Value() + chimeraTexCoord1Value() + chimeraColorValue();
                entity = chimeraMcEntityValue();
            }
            """;
    private static final String MODERN_BODY = """
            layout(location = 0) out vec4 lmcoord;
            layout(location = 1) out vec2 entity;
            layout(location = 2) out vec4 material;

            void main() {
                gl_Position = chimeraFtransform();
                lmcoord = chimeraTexCoord0Value() + chimeraTexCoord1Value() + chimeraColorValue();
                entity = chimeraMcEntityValue() + chimeraMidTexCoordValue();
                material = chimeraMidBlockValue() + chimeraTangentValue() + vec4(chimeraNormalValue(), 0.0);
            }
            """;

    private static String legacy() {
        return "#version 460\n" + GlslVertexPreambles.TERRAIN_VERTEX_PREAMBLE + LEGACY_BODY;
    }

    private static String modern() {
        return "#version 460\n" + GlslVertexPreambles.MODERN_TERRAIN_VERTEX_PREAMBLE + MODERN_BODY;
    }

    /** Terrain and shadow stages, legacy and modern: the shadow preambles drop a matrix and keep the inputs. */
    private static String[] stages() {
        return new String[] {legacy(), modern(),
                "#version 460\n" + GlslVertexPreambles.SHADOW_VERTEX_PREAMBLE + LEGACY_BODY,
                "#version 460\n" + GlslVertexPreambles.MODERN_SHADOW_VERTEX_PREAMBLE + MODERN_BODY};
    }

    @Test
    void theTerrainInputsBecomeGlobals() {
        for (String stage : stages()) {
            String fed = InstancedTerrainStage.fedByGlobals(stage);
            assertFalse(fed.contains(") in "), "no terrain input is left");
            assertTrue(fed.contains("vec3 chimeraWorldPosition() {\n    return chimeraInstancedPosition;\n}\n"));
            assertTrue(fed.contains("return vec4(chimeraInstancedTexCoord, 0.0, 1.0);\n}\n"));
            assertFalse(fed.contains("round(ChunkOffset"), "no chunk offset");
            assertTrue(fed.contains("return vec2(float(inMaterialId), float(inRenderType));"),
                    "the other helpers decode as before");
        }
    }

    @Test
    void anotherStageIsRefused() {
        String entity = "#version 450\nlayout(location = 0) in vec3 Position;\nvoid main() {}\n";
        assertTrue(assertThrows(IllegalStateException.class, () -> InstancedTerrainStage.fedByGlobals(entity))
                .getMessage().contains("inPositionLight"));
        String moved = legacy().replace("vec3 chimeraWorldPosition() {", "vec3 chimeraPosition() {");
        assertTrue(assertThrows(IllegalStateException.class, () -> InstancedTerrainStage.fedByGlobals(moved))
                .getMessage().contains("chimeraWorldPosition"));
    }

    @Test
    void aTerrainStageDrawsInstances() {
        for (String stage : stages()) {
            Map<String, String> stages = InstancedStages.aroundTerrain(stage, 1);
            assertTrue(stages.size() >= 2, "the stand-in, in the level and on a structure");
            stages.forEach((label, glsl) -> {
                MemoryUtil.memFree(GlslCompiler.compile(label, glsl, Shaderc.shaderc_glsl_vertex_shader,
                        GlslCompiler::optimize));
                assertEquals(1, glsl.split("void main\\(", -1).length - 1, "only Flywheel's is left a main");
                assertTrue(glsl.contains("#define _CHIMERA_UNIFORMS 1\n"), "buffers follow the pack's bindings");
            });
        }
    }
}
