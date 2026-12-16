// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Iris binds images in every stage, so an entity-family vertex stage keeps an image the plan binds. */
final class VertexStageImageTest {
    private static final String VERTEX = """
            #version 430 compatibility
            layout (rgba8) uniform image3D cimage3_colored_light;
            varying vec2 texcoord;
            void main() {
                texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).st;
                imageStore(cimage3_colored_light, ivec3(gl_Vertex.xyz), vec4(1.0));
                gl_Position = ftransform();
            }
            """;
    private static final String FRAGMENT = "#version 430 compatibility\nvarying vec2 texcoord;\n"
            + "void main() { gl_FragColor = vec4(texcoord, 0.0, 1.0); }\n";

    @Test
    void aParticleVertexStoresToAnImageThePlanBinds() {
        String converted = convert(Set.of("cimage3_colored_light")).source();
        assertTrue(PackPipelines.STORAGE_IMAGE_DECLARATION.matcher(converted).find(), converted);
        assertTrue(converted.contains("imageStore(cimage3_colored_light"), converted);
    }

    /** The first planning round knows no images and refuses the stage; the scan's round must plan it again. */
    @Test
    void analysisAdmitsAVertexStageThatStoresToAPackImage(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"),
                "image.cimage3_colored_light = light_sampler rgba rgba8 unsigned_byte false false 8 4 8\n");
        Files.writeString(shaders.resolve("gbuffers_particles.vsh"), VERTEX);
        Files.writeString(shaders.resolve("gbuffers_particles.fsh"), FRAGMENT);
        PackProgramPlan particles = PackProbe.analyze(root).plan().program("gbuffers_particles");
        assertTrue(particles.executable(), particles.deviations().toString());
        assertTrue(particles.convertedVertex().contains("imageStore(cimage3_colored_light"));
    }

    @Test
    void anImageThePlanDoesNotBindStillRefusesTheStage() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> convert(Set.of()));
        assertEquals("unsupported entity vertex sampler: cimage3_colored_light", refused.getMessage());
    }

    private static LegacyGlslConverter.TerrainVertexConversion convert(Set<String> images) {
        UniformRegistry.ProgramInterface vertex = InterfacePlanner.plan(VERTEX, UniformRegistry.Stage.PARTICLE);
        return EntityVertexBridge.convertParticleVertexChecked(VERTEX, null, FRAGMENT, Map.of(), false, List.of(),
                new EntityVertexBridge.VertexSamplerPlan(vertex, new int[0], images));
    }
}
