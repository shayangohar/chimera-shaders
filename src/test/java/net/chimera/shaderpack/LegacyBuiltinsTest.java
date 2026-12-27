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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The legacy names Iris 1.21.1 translates, each compiled as a pack's stage reads it. */
final class LegacyBuiltinsTest {
    @Test
    void theOldTextureFunctionsAreRenamed() {
        String converted = LegacyGlslConverter.convertTextureCalls("""
                #version 460
                layout(binding = 0) uniform sampler2D image2;
                layout(binding = 1) uniform sampler3D image3;
                layout(location = 0) out vec4 color;
                void main() {
                    vec2 size = vec2(textureSize2D(image2, 0));
                    color = texture2DGrad(image2, size, vec2(0.0), vec2(0.0))
                            + texture3DGrad(image3, vec3(size, 0.0), vec3(0.0), vec3(0.0))
                            + texture3DProj(image3, vec4(size, 0.0, 1.0));
                }
                """);
        assertNull(PackCompileTest.compile(converted, false), converted);
    }

    /** The rename would leave this function calling itself. */
    @Test
    void aPacksOwnFunctionKeepsItsName() {
        String converted = LegacyGlslConverter.convertTextureCalls("""
                #version 460
                layout(binding = 0) uniform sampler2D image;
                layout(location = 0) out vec4 color;
                vec4 texture2DGrad(sampler2D s, vec2 uv, vec2 dx, vec2 dy) { return textureGrad(s, uv, dx, dy); }
                void main() { color = texture2DGrad(image, vec2(0.5), vec2(0.0), vec2(0.0)); }
                """);
        assertNull(PackCompileTest.compile(converted, false), converted);
    }

    /** Vulkan GLSL has types of these names. A pack may also only add an overload to GL's functions. */
    @Test
    void aPacksOwnTexture2DAndTexture3DCompile(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        for (String program : List.of("composite", "gbuffers_terrain", "gbuffers_entities")) {
            Files.writeString(shaders.resolve(program + ".fsh"), """
                    #version 330 compatibility
                    uniform sampler2D noisetex;
                    out vec4 color;
                    vec4 texture2D(sampler2D s, vec2 uv) { return texture(s, uv); }
                    vec4 texture3D(sampler2D s, vec3 cell) { return texture2D(s, cell.xy + cell.z); }
                    void main() { color = texture3D(noisetex, vec3(0.5)); }
                    """);
        }
        Files.writeString(shaders.resolve("composite1.fsh"), """
                #version 120
                uniform sampler2D noisetex;
                vec4 texture2D(sampler2D s, vec2 uv, vec2 size) { return texture2D(s, uv + 0.5 / size); }
                void main() {
                    gl_FragData[0] = texture2D(noisetex, vec2(0.5), vec2(64.0)) + texture2D(noisetex, vec2(0.5));
                }
                """);
        assertEveryProgramCompiles(root);
    }

    /** No vertex format carries a coordinate past the lightmap's, so those read GL's default. */
    @Test
    void everyWorldLaneReadsTheInverseMatricesAndUnusedCoordinates(@TempDir Path root) throws IOException {
        String vertex = """
                #version 120
                varying vec4 point;
                void main() {
                    point = gl_ModelViewMatrixInverse * gl_ProjectionMatrixInverse * gl_Vertex
                            + gl_MultiTexCoord4 + gl_MultiTexCoord7;
                    gl_Position = ftransform();
                }
                """;
        String fragment = """
                #version 120
                varying vec4 point;
                void main() { gl_FragData[0] = point; }
                """;
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        for (String program : List.of("gbuffers_basic", "gbuffers_textured_lit", "gbuffers_clouds", "shadow")) {
            Files.writeString(shaders.resolve(program + ".vsh"), vertex);
            Files.writeString(shaders.resolve(program + ".fsh"), fragment);
        }
        assertEveryProgramCompiles(root);
    }

    /** Iris translates the inverse matrices in the stages between too. */
    @Test
    void aGeometryStageReadsTheInverseMatrices(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), """
                #version 330 compatibility
                void main() { gl_Position = ftransform(); }
                """);
        Files.writeString(shaders.resolve("gbuffers_terrain.gsh"), """
                #version 330 compatibility
                layout(triangles) in;
                layout(triangle_strip, max_vertices = 3) out;
                out vec4 point;
                void main() {
                    for (int i = 0; i < 3; i++) {
                        gl_Position = gl_in[i].gl_Position;
                        point = gl_ModelViewMatrixInverse * gl_ProjectionMatrixInverse * gl_Position;
                        EmitVertex();
                    }
                    EndPrimitive();
                }
                """);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), """
                #version 330 compatibility
                in vec4 point;
                void main() { gl_FragData[0] = point; }
                """);
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        PackProgramPlan terrain = analysis.plan().program("gbuffers_terrain");
        assertTrue(terrain.executable() && terrain.convertedGeometry() != null, terrain.deviations().toString());
        assertEquals(List.of(), PackCompileTest.compilePrograms(root, analysis, "gbuffers_terrain"::equals));
    }

    /** Iris keeps gl_FrontColor to the vertex stage, so gl_Color reads zero behind a pack's own one. */
    @Test
    void aFragmentReadsNoVertexColour(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("gbuffers_entities.vsh"), """
                #version 120
                void main() { gl_FrontColor = gl_Color; gl_Position = ftransform(); }
                """);
        Files.writeString(shaders.resolve("gbuffers_entities.fsh"), """
                #version 120
                void main() { gl_FragData[0] = gl_Color; }
                """);
        PackProbe.Analysis analysis = assertEveryProgramCompiles(root);
        String vertex = analysis.plan().program("gbuffers_entities").convertedVertex();
        assertTrue(vertex.contains("irs_Color = vec4(0);"), vertex);
        assertFalse(vertex.contains("out vec4 chimera_FrontColor"), vertex);
    }

    /** Iris gives an unlocated outColorN location N, in core mode alone; GL numbers any other output from 0. */
    @Test
    void anOutColorTakesTheLocationItsNameGives(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        String vertex = """
                #version 330 core
                in vec3 vaPosition;
                uniform mat4 modelViewMatrix;
                uniform mat4 projectionMatrix;
                void main() { gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition, 1.0); }
                """;
        String fragment = """
                #version 330 core
                /* RENDERTARGETS: 1,2,3,4 */
                out vec4 outColor3;
                out vec4 other;
                out vec4 outColor1;
                void main() { outColor3 = vec4(3.0); other = vec4(0.0); outColor1 = vec4(1.0); }
                """;
        for (String program : List.of("composite", "gbuffers_entities")) {
            Files.writeString(shaders.resolve(program + ".vsh"), vertex);
            Files.writeString(shaders.resolve(program + ".fsh"), fragment);
        }
        Files.writeString(shaders.resolve("composite1.vsh"), vertex.replace("core", "compatibility"));
        Files.writeString(shaders.resolve("composite1.fsh"), """
                #version 330 compatibility
                /* RENDERTARGETS: 1,2,3,4 */
                out vec4 outColor3;
                void main() { outColor3 = vec4(3.0); }
                """);
        PackPlan plan = assertEveryProgramCompiles(root).plan();
        assertEquals(List.of(0, 1, 3), plan.program("composite").targetPlan().outputLocations());
        assertEquals(List.of(0, 1, 3), plan.program("gbuffers_entities").geometryOutputPlan().outputLocations());
        assertEquals(List.of(0), plan.program("composite1").targetPlan().outputLocations());
    }

    private static PackProbe.Analysis assertEveryProgramCompiles(Path root) {
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        Set<String> rejected = PackCompileTest.rejectedPrograms(root, analysis);
        rejected.removeAll(ProgramReportRules.IRIS_FALLBACK_SOURCES);
        assertEquals(Set.of(), rejected, () -> rejected.stream()
                .map(name -> name + "=" + analysis.plan().program(name).deviations()).toList().toString());
        assertEquals(List.of(), PackCompileTest.run(root, analysis).failures());
        return analysis;
    }
}
