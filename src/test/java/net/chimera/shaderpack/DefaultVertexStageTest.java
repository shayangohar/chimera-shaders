// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A program that ships a fragment stage alone draws behind the vertex stage Iris writes for it. */
final class DefaultVertexStageTest {
    /** Through their fallbacks these programs stand in for every world and shadow lane. */
    @Test
    void everyLaneDrawsALoneFragment(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        String fragment = """
                #version 120
                uniform sampler2D texture;
                uniform sampler2D lightmap;
                uniform float wetness;
                void main() {
                    vec4 light = texture2D(lightmap, gl_TexCoord[1].st) + gl_TexCoord[2] * wetness;
                    gl_FragData[0] = texture2D(texture, gl_TexCoord[0].st) * light * gl_Color;
                }
                """;
        for (String program : List.of("gbuffers_basic", "gbuffers_textured_lit", "gbuffers_clouds",
                "gbuffers_spidereyes", "gbuffers_armor_glint", "gbuffers_beaconbeam", "shadow")) {
            Files.writeString(shaders.resolve(program + ".fsh"), fragment);
        }
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        Set<String> rejected = PackCompileTest.rejectedPrograms(root, analysis);
        rejected.removeAll(ProgramReportRules.IRIS_FALLBACK_SOURCES);
        assertEquals(Set.of(), rejected, () -> rejected.stream()
                .map(name -> name + "=" + analysis.plan().program(name).deviations()).toList().toString());
        assertEquals(List.of(), PackCompileTest.run(root, analysis).failures());
        for (String program : List.of("gbuffers_terrain", "gbuffers_water", "shadow")) {
            String vertex = analysis.plan().program(program).convertedVertex();
            assertTrue(vertex.contains("chimera_TexCoord0 = mat4(1.0) * chimeraTexCoord0Value();")
                    && vertex.contains("* chimeraTexCoord1Value();")
                    && vertex.contains("irs_Color = chimeraColorValue();"), vertex);
        }
    }

    /** The stage writes only GL's own varyings, so one the pack named itself reads zero, as under Iris. */
    @Test
    void aFullscreenPassReadsZeroInItsOwnVarying(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("composite.fsh"), """
                #version 120
                uniform sampler2D colortex0;
                varying vec2 texcoord;
                void main() { gl_FragData[0] = texture2D(colortex0, gl_TexCoord[0].st + texcoord) * gl_Color; }
                """);
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        PackProgramPlan composite = analysis.plan().program("composite");
        assertTrue(composite.executable()
                && composite.deviations().contains(CrossStageRepair.UNWRITTEN_ZEROED + "texcoord"),
                composite.deviations().toString());
        assertTrue(composite.convertedVertex().contains("vec4(chimeraFullscreenUv(), 0.0, 1.0)")
                && composite.convertedVertex().contains("irs_Color = vec4(1.0"), composite.convertedVertex());
        assertEquals(List.of(), PackCompileTest.run(root, analysis).failures());
    }
}
