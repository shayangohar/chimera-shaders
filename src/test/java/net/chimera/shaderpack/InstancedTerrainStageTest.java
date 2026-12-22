// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.chimera.flywheel.InstancedStages;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.render.shader.GlslCompiler;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

/** A pack's converted terrain stage draws Flywheel's block geometry, fed by globals in place of a terrain vertex. */
public final class InstancedTerrainStageTest {
    /** The view binding in the draw test follows Flywheel's descriptors. */
    public static String motionVertex() {
        return colourVertex().replace("binding = 0) uniform ViewUBO", "binding = 9) uniform ViewUBO");
    }

    /** A motion-only draw on the test device, which has one colour attachment. */
    public static ObjectMotionOutput.Stages motion(String vertex) {
        return ObjectMotionOutput.addToInstances(vertex, "#version 460\nvoid main() {}\n", List.of(
                new PackDescriptorLayout.Field("mat4", "MVP"), new PackDescriptorLayout.Field("mat4", "LightMVP"),
                new PackDescriptorLayout.Field("vec4", "ChimeraCameraFraction"),
                new PackDescriptorLayout.Field("vec4", "ChimeraTexCoordShrink")), 0);
    }

    @Test
    void thePackReadsInstanceMotionFromEachShippedShader() {
        InstancedStages.aroundTerrain(modern(), 1).forEach((label, glsl) -> {
            var written = motion(ChimeraTerrainPipelines.withSeparateAo(glsl));
            MemoryUtil.memFree(GlslCompiler.compile(label, written.vertex(), Shaderc.shaderc_glsl_vertex_shader,
                    GlslCompiler.Settings.OPTIMIZED));
            MemoryUtil.memFree(GlslCompiler.compile(label, written.fragment(), Shaderc.shaderc_glsl_fragment_shader,
                    GlslCompiler.Settings.OPTIMIZED));
        });
    }

    /** Sends the terrain colour to the pixel test, including brightness in alpha. */
    public static String colourVertex() {
        return "#version 460\n" + GlslVertexPreambles.MODERN_TERRAIN_VERTEX_PREAMBLE + """
                layout(location = 0) out vec4 tint;
                void main() {
                    tint = chimeraColorValue();
                    gl_Position = flw_viewProjection * chimeraVertexValue();
                }
                """;
    }

    /** Sends the texture coordinates to the pixel test. */
    public static String texCoordVertex() {
        return "#version 460\n" + GlslVertexPreambles.MODERN_TERRAIN_VERTEX_PREAMBLE + """
                layout(location = 0) out vec2 uv;
                void main() {
                    uv = chimeraTexCoord0Value().xy;
                    gl_Position = flw_viewProjection * chimeraVertexValue();
                }
                """;
    }

    /** A Colorwheel fragment stage as planning serves it, its overlay sampler at the binding the draw test writes. */
    public static String colorwheelFragment(String fragment, int overlayBinding) {
        String sampler = "uniform sampler2D " + PackResourcePlan.OVERLAY_SAMPLER + ";";
        return ColorwheelStages.served(ColorwheelStages.withOverlay(fragment))
                .replace(sampler, "layout(binding = " + overlayBinding + ") " + sampler);
    }

    /** Reads the real pack helpers in FlywheelDrawTest, with the instance's view block for projection. */
    public static String tangentVertex(boolean terrain) {
        String preamble = terrain ? GlslVertexPreambles.MODERN_TERRAIN_VERTEX_PREAMBLE
                : GlslVertexPreambles.ENTITY_VERTEX_PREAMBLE;
        String position = terrain ? "chimeraVertexValue()" : "chimeraEntityVertexValue()";
        String tangent = terrain ? "chimeraTangentValue()" : "chimeraEntityTangentValue()";
        return "#version 460\n" + preamble + """
                layout(location = 0) flat out vec4 frame;
                void main() {
                    frame = %s;
                    gl_Position = flw_viewProjection * %s;
                }
                """.formatted(tangent, position);
    }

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
                "#version 460\n" + GlslVertexPreambles.MODERN_SHADOW_VERTEX_PREAMBLE + MODERN_BODY,
                // a modern stage that keeps only the inputs it reads
                TerrainVertexInputs.trim("#version 460\n" + GlslVertexPreambles.MODERN_TERRAIN_VERTEX_PREAMBLE
                        + LEGACY_BODY).source()};
    }

    @Test
    void theTerrainInputsBecomeGlobals() {
        for (String stage : stages()) {
            String fed = InstancedTerrainStage.fedByGlobals(stage);
            assertTrue(fed.contains("vec3 chimeraWorldPosition() {\n    return chimeraInstancedPosition;\n}\n"));
            assertTrue(fed.contains("return vec4(chimeraInstancedTexCoord, 0.0, 1.0);\n}\n"));
            assertFalse(fed.contains("round(ChunkOffset"), "no chunk offset");
            assertFalse(fed.contains("inTangent."), "the instance already transformed its tangent");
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
            InstancedStages.aroundTerrain(stage, 1).forEach((label, glsl) -> {
                for (String variant : new String[] {glsl, ChimeraTerrainPipelines.withSeparateAo(glsl)}) {
                    MemoryUtil.memFree(GlslCompiler.compile(label, variant, Shaderc.shaderc_glsl_vertex_shader,
                            GlslCompiler.Settings.OPTIMIZED));
                }
            });
        }
    }
}
