// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.chimera.render.shader.GlslCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An eyes draw fetches its NO_OVERLAY UV1 (0, 10) from VulkanMod's 1x1 overlay image. Iris's GL reads
 * that fetch as (0, 0, 0, 1); NVIDIA reads zero there, an opaque black entityColor over the eyes.
 */
final class EntityOverlayColorTest {
    private static final String FRAGMENT =
            "#version 120\nuniform vec4 entityColor;\nvoid main() { gl_FragColor = entityColor; }\n";

    @Test
    void aFetchOutsideTheBoundOverlayReadsGlsEmptyTexel() {
        String fragment = EntityOverlayColor.inject(FRAGMENT);
        int fetch = fragment.indexOf("vec4 chimeraOverlayTexel = all(lessThan(uvec2(chimeraOverlayUV), "
                + "uvec2(textureSize(chimeraOverlay, 0)))) ? texelFetch(chimeraOverlay, chimeraOverlayUV, 0)"
                + " : vec4(0.0, 0.0, 0.0, 1.0);");
        int served = fragment.indexOf("entityColor = vec4(chimeraOverlayTexel.rgb, 1.0 - chimeraOverlayTexel.a);");
        assertTrue(fetch >= 0 && served > fetch && served < fragment.indexOf("gl_FragColor"),
                "entityColor is served from the texel before the pack reads it: " + fragment);
        assertTrue(fragment.contains("if (entityColor.a == 0.0) entityColor = vec4(0.0);"),
                "the empty texel leaves entityColor's alpha 0, so nothing is mixed over the eyes");
    }

    /** The fetch and the colour served from it compile in a Vulkan fragment stage. */
    @Test
    void theServedColourCompiles() {
        String fragment = EntityOverlayColor.inject("""
                #version 460
                layout(location = 0) flat in ivec2 chimeraOverlayUV;
                layout(location = 0) out vec4 color;
                uniform vec4 entityColor;
                void main() { color = entityColor; }
                """);
        MemoryUtil.memFree(GlslCompiler.compile("overlay.fsh", fragment, Shaderc.shaderc_glsl_fragment_shader,
                new GlslCompiler.Settings(false, true, List.of())));
    }

    /**
     * The vertex stage beside an injected fragment loses an unread declaration as Iris's EntityPatcher deletes
     * it, read outside comments: a comment before it does not hide it, and one inside a comment is not code.
     */
    @Test
    void anUnreadVertexDeclarationIsFoundOutsideComments() {
        String commented = "#version 120\n/* tint */ uniform vec4 entityColor;\n"
                + "void main() { gl_Position = ftransform(); }\n";
        assertEquals("#version 120\n\nvoid main() { gl_Position = ftransform(); }\n",
                EntityOverlayColor.withoutUnreadDeclaration(commented));
        String disabled = "#version 120\n/*\nuniform vec4 entityColor;\n*/\n"
                + "void main() { gl_Position = ftransform(); }\n";
        assertEquals(disabled, EntityOverlayColor.withoutUnreadDeclaration(disabled));
    }

    /** A shadow geometry stage reads the primitive's first vertex the same way. */
    @Test
    void aGeometryStageFetchIsGuardedToo() {
        String geometry = "#version 150\nlayout(triangles) in;\nlayout(triangle_strip, max_vertices = 3) out;\n"
                + "uniform vec4 entityColor;\nvoid main() { if (entityColor.a > 0.5) EmitVertex(); }\n";
        EntityOverlayColor.ShadowStages stages = EntityOverlayColor.injectShadow(
                "#version 150\nin ivec2 UV1;\nvoid main() { gl_Position = vec4(0.0); }\n", geometry,
                "#version 150\nvoid main() {}\n", true);
        assertTrue(stages.geometry().contains("all(lessThan(uvec2(chimeraOverlayUV[0]), "
                + "uvec2(textureSize(chimeraOverlay, 0)))) ? texelFetch(chimeraOverlay, chimeraOverlayUV[0], 0)"
                + " : vec4(0.0, 0.0, 0.0, 1.0);"), stages.geometry());
    }

    /** RenderPearl mixes entityColor in gbuffers_entities.vsh; Shrimple's voxel light reads it in both stages. */
    @Test
    void anEntityVertexReadsItsOwnTexel(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        String vertex = """
                #version 120
                uniform vec4 entityColor;
                varying vec4 tint;
                void main() { tint = gl_Color + entityColor; gl_Position = ftransform(); }
                """;
        String fragment = """
                #version 120
                uniform vec4 entityColor;
                varying vec4 tint;
                void main() { gl_FragData[0] = mix(tint, entityColor, entityColor.a); }
                """;
        for (String program : List.of("gbuffers_entities", "gbuffers_hand", "shadow")) {
            Files.writeString(shaders.resolve(program + ".vsh"), vertex);
            Files.writeString(shaders.resolve(program + ".fsh"), program.equals("gbuffers_hand")
                    ? "#version 120\nvarying vec4 tint;\nvoid main() { gl_FragData[0] = tint; }\n" : fragment);
        }
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        assertEquals(List.of(), PackCompileTest.run(root, analysis).failures());
        for (String program : List.of("gbuffers_entities", "gbuffers_hand", "shadow_entities", "shadow_block")) {
            PackProgramPlan plan = analysis.plan().program(program);
            assertTrue(plan.executable(), program + " rejected: " + plan.deviations());
            assertTrue(plan.convertedVertex().contains("texelFetch(chimeraOverlay, UV1, 0)"), plan.convertedVertex());
        }
        // text has no overlay coordinates, so its entityColor is zero in both stages
        String text = EntityVertexBridge.layoutVertexForFormat(analysis.plan().program("gbuffers_entities")
                .convertedVertex(), DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP);
        assertFalse(text.contains("texelFetch(chimeraOverlay"), text);
    }

    /** Iris passes the first vertex's colour on to the fragment behind a geometry stage. */
    @Test
    void aShadowFragmentBehindAGeometryStageReadsTheOverlay(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shadow.vsh"), """
                #version 430 compatibility
                uniform vec4 entityColor;
                out vec4 tintV;
                void main() { tintV = entityColor; gl_Position = ftransform(); }
                """);
        String geometry = """
                #version 430 compatibility
                layout(triangles) in;
                layout(triangle_strip, max_vertices = 3) out;
                uniform vec4 entityColor;
                in vec4 tintV[];
                out vec4 tint;
                void main() {
                    for (int i = 0; i < 3; i++) {
                        gl_Position = gl_in[i].gl_Position;
                        tint = tintV[i] + entityColor;
                        EmitVertex();
                    }
                    EndPrimitive();
                }
                """;
        Files.writeString(shaders.resolve("shadow.fsh"), """
                #version 430 compatibility
                uniform vec4 entityColor;
                in vec4 tint;
                void main() { gl_FragData[0] = mix(tint, entityColor, entityColor.a); }
                """);
        // with and without a read of its own in the geometry stage
        for (String stage : List.of(geometry, geometry.replace("uniform vec4 entityColor;\n", "")
                .replace(" + entityColor", ""))) {
            Files.writeString(shaders.resolve("shadow.gsh"), stage);
            PackProbe.Analysis analysis = PackProbe.analyze(root);
            assertEquals(List.of(), PackCompileTest.run(root, analysis).failures());
            for (String program : List.of("shadow_entities", "shadow_block")) {
                PackProgramPlan plan = analysis.plan().program(program);
                assertTrue(plan.executable(), program + " rejected: " + plan.deviations());
                assertFalse(plan.deviations().contains("UNIFORM_DEFAULTED:entityColor"), plan.deviations().toString());
                assertTrue(plan.convertedVertex().contains("texelFetch(chimeraOverlay, UV1, 0)"),
                        plan.convertedVertex());
                assertTrue(plan.convertedGeometry().contains("texelFetch(chimeraOverlay, chimeraOverlayUV[0], 0)")
                        && plan.convertedGeometry().contains("entityColorGS = entityColor;"),
                        plan.convertedGeometry());
                assertTrue(plan.convertedFragment().contains("mix(tint, entityColorGS, entityColorGS.a)"),
                        plan.convertedFragment());
            }
        }
    }
}
