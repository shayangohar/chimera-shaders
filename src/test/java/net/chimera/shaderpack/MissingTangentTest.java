// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.render.shader.GlslCompiler;
import net.chimera.shaderpack.FamilyAdapterPlan.VertexContract;
import net.chimera.testing.GpuQuad;
import net.chimera.testing.HeadlessVulkan;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.shaderc.Shaderc;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_SFLOAT;

/** On a layout without a tangent, at_tangent is at a right angle to the normal, as for particles, not GL's default. */
final class MissingTangentTest {
    /** Packs the tangent as Alpha Piscium does, and writes a colour after it. */
    private static final String VERTEX = """
            #version 330 compatibility
            in vec4 at_tangent;
            out vec3 shown;
            flat out uint turned;
            vec2 wrapped(vec2 v) {
                return (1.0 - abs(v.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(v, vec2(0.0)));
            }
            void main() {
                gl_Position = vec4(gl_Vertex.xy / 8.0, 0.5, 1.0);
                vec3 tangent = normalize(gl_NormalMatrix * normalize(at_tangent.xyz));
                vec3 folded = tangent / (abs(tangent.x) + abs(tangent.y) + abs(tangent.z));
                folded.xy = folded.z >= 0.0 ? folded.xy : wrapped(folded.xy);
                turned = packSnorm4x8(vec4(folded, 1.0));
                shown = %s;
            }
            """;
    private static final String FRAGMENT = "#version 330 compatibility\nin vec3 shown;\nflat in uint turned;\n";
    private static final Map<String, Integer> LOCATIONS = Map.of("shown", 0, "turned", 1);
    private static final List<VertexContract> HOST_LAYOUTS = List.of(VertexContract.HOST_LINE,
            VertexContract.HOST_GLINT, VertexContract.HOST_LIGHTNING, VertexContract.HOST_LEASH,
            VertexContract.HOST_TEXT_BACKGROUND, VertexContract.HOST_POSITION_TEX,
            VertexContract.HOST_POSITION_TEX_COLOR);

    private static String converted(VertexContract contract, String shown) {
        String source = VERTEX.formatted(shown);
        if (HostLayoutVertexBridge.SKY_CONTRACTS.contains(contract)) {
            return HostLayoutVertexBridge.convertSkyVertexChecked(source, null, FRAGMENT, contract, LOCATIONS, false,
                    List.of(), null).source();
        }
        return HostLayoutVertexBridge.convertHostLayoutVertexChecked(contract, source, FRAGMENT, LOCATIONS, false,
                List.of(), null).source();
    }

    @Test
    void everyLayoutWithoutATangentGivesOne() {
        List<VertexContract> contracts = new ArrayList<>(HOST_LAYOUTS);
        contracts.addAll(HostLayoutVertexBridge.SKY_CONTRACTS);
        Map<String, String> stages = new TreeMap<>();
        for (VertexContract contract : contracts) stages.put(contract.name(), converted(contract, "vec3(1.0)"));
        stages.put("clouds", HostLayoutVertexBridge.convertCloudVertexChecked(VERTEX.formatted("vec3(1.0)"), null,
                FRAGMENT, LOCATIONS, false, List.of(), null).source());
        for (var stage : stages.entrySet()) {
            String source = stage.getValue();
            assertTrue(source.contains("normalize(chimeraEntityTangentValue().xyz)"), stage.getKey() + ":\n" + source);
            assertTrue(source.contains("const vec4 ChimeraPackedTangent = "), stage.getKey());
            assertNull(PackCompileTest.compile(source, true), stage.getKey());
        }
        // a beam's layout is widened and has a tangent of its own
        assertTrue(converted(VertexContract.HOST_BEACON, "vec3(1.0)")
                .contains("layout(location = 7) in vec4 ChimeraPackedTangent;"));
    }

    /** The vertex's own normal runs along the line, so a tangent to that one can be parallel to the pack's. */
    @Test
    void aWidenedLineGivesOneToItsNormal() {
        String widened = IrisCoreProfile.prepareLineVertex(VERTEX.formatted("gl_Normal"), null, false);
        String source = HostLayoutVertexBridge.convertHostLayoutVertexChecked(VertexContract.HOST_LINE, widened,
                FRAGMENT, LOCATIONS, false, InterfacePlanner.scanUniformDeclarations(widened), null).source();
        assertTrue(source.contains("normalize(" + UnboundAttributes.TANGENT + ".xyz)"), source);
        assertTrue(source.contains("shown = vec3(0.0, 0.0, 1.0)"), source);
    }

    /** A shadow lane's normal is the vertex's, but for a widened line, whose is +Z. */
    @Test
    void shadowLanesGiveOneToo() {
        for (VertexContract contract : List.of(VertexContract.HOST_LIGHTNING, VertexContract.HOST_LEASH,
                VertexContract.HOST_TEXT, VertexContract.HOST_WATER_MASK, VertexContract.HOST_POSITION_TEX)) {
            assertEquals("chimeraEntityTangentValue()", shadowTangent(contract), contract.name());
        }
        assertEquals(UnboundAttributes.TANGENT, shadowTangent(VertexContract.HOST_LINE));
    }

    private static String shadowTangent(VertexContract contract) {
        String preamble = GlslVertexPreambles.shadowLanePreamble(contract);
        int start = preamble.indexOf("vec4 chimeraTangentValue() {");
        return preamble.substring(preamble.indexOf("return ", start) + 7, preamble.indexOf(';', start));
    }

    /** A pack declares it as the type it wants. */
    @Test
    void itIsCutToTheDeclaredType() {
        assertEquals("vec3 t = chimeraEntityTangentValue().xyz;",
                HostLayoutVertexBridge.unboundMaterialAttributes("in vec3 at_tangent;\nvec3 t = at_tangent;").strip());
        assertEquals("const vec3 at_tangent = vec4(0.0, -1.0, 0.0, 1.0).xyz;",
                UnboundAttributes.substitute("in vec3 at_tangent;", name -> true));
    }

    /** NVIDIA's compiler dropped every output of a stage that packed a tangent it knew to be NaN. */
    @Test
    void whatTheStageWritesAfterItSurvives() {
        HeadlessVulkan.assumeEnabled();
        for (VertexContract contract : List.of(VertexContract.HOST_LIGHTNING, VertexContract.HOST_LINE)) {
            assertEquals(0x336699, drawn(contract, "vec3(0.2, 0.4, 0.6)"), contract.name());
            assertEquals(0xFFFFFF, drawn(contract, "vec3(abs(length(at_tangent.xyz) - 1.0) < 1.0e-3,"
                    + " abs(dot(at_tangent.xyz, gl_Normal)) < 1.0e-3, at_tangent.w)"), "unit, and at a right angle");
        }
    }

    /** The colour of a quad 16 across, in the vertex format of {@code contract}. */
    private static int drawn(VertexContract contract, String shown) {
        // an identity the compiler can't see through, as in game
        String identity = "mat4(1.0 + float(gl_VertexIndex) * 1.0e-9)";
        String stage = converted(contract, shown);
        String standing = stage.replace(GlslVertexPreambles.DYNAMIC_TRANSFORMS_BLOCK, "mat4 ModelViewMat = " + identity
                        + ";\nmat4 TextureMat = " + identity + ";\nvec4 ColorModulator = vec4(1.0);\n"
                        + "float LineWidth = 1.0;\n")
                .replace(GlslVertexPreambles.PROJECTION_BLOCK, "mat4 ProjMat = " + identity + ";\n");
        assertTrue(!standing.contains("binding ="), "the blocks are gone: " + standing);
        ByteBuffer module = GlslCompiler.compile("tangent", standing, Shaderc.shaderc_glsl_vertex_shader,
                GlslCompiler.Settings.OPTIMIZED);
        boolean line = contract == VertexContract.HOST_LINE;
        var layout = new GpuQuad.Layout(40, line ? new int[] {VK_FORMAT_R32G32B32_SFLOAT,
                VK_FORMAT_R32G32B32A32_SFLOAT, VK_FORMAT_R32G32B32_SFLOAT}
                : new int[] {VK_FORMAT_R32G32B32_SFLOAT, VK_FORMAT_R32G32B32A32_SFLOAT},
                line ? new int[] {0, 12, 28} : new int[] {0, 12});
        return GpuQuad.colourAt(0, 0, module, layout, vertices -> {
            for (int[] corner : new int[][] {{-8, -8}, {8, -8}, {8, 8}, {-8, 8}}) {
                vertices.putFloat(corner[0]).putFloat(corner[1]).putFloat(0);
                vertices.putFloat(1).putFloat(1).putFloat(1).putFloat(1);
                vertices.putFloat(0.6F).putFloat(0).putFloat(0.8F);
            }
        }, List.of());
    }
}
