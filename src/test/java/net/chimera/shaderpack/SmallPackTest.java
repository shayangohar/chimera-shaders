// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Plain GLSL and settings Iris runs, which small packs use and the tested packs do not: every program must run. */
final class SmallPackTest {
    private static final String POST_VERTEX = """
            #version 120
            varying vec2 uv;
            void main() { uv = gl_MultiTexCoord0.xy; gl_Position = ftransform(); }
            """;
    private static final String POST_FRAGMENT = """
            #version 120
            uniform sampler2D colortex0;
            varying vec2 uv;
            void main() { gl_FragData[0] = texture2D(colortex0, uv); }
            """;
    private static final String WORLD_FRAGMENT = """
            #version 120
            uniform sampler2D texture;
            varying vec2 uv;
            varying vec4 tint;
            void main() { gl_FragData[0] = texture2D(texture, uv) * tint; }
            """;

    @TempDir
    private Path root;

    private void runs(String program, Map<String, String> files) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        for (var file : files.entrySet()) Files.writeString(shaders.resolve(file.getKey()), file.getValue());
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        assertTrue(analysis.plan().shouldAttempt(program) && analysis.report().shouldAttempt(program),
                () -> program + ": " + analysis.report().program(program).deviations());
        assertEquals(List.of(), PackCompileTest.run(root, analysis).failures());
        TargetStep step = PackTargetGraphPlan.build(analysis.plan().programs(), analysis.config(),
                analysis.plan().resources(), 1920, 1080, 8, 16384).step(program);
        assertTrue(step == null || step.executable(), () -> program + " is skipped: " + step.deviations());
    }

    private void post(String fragment, String properties) throws IOException {
        runs("composite", Map.of("composite.vsh", POST_VERTEX, "composite.fsh", fragment,
                "shaders.properties", properties));
    }

    /** The legacy terrain bridge serves none of these, so the stage takes the modern one. */
    @Test
    void aSimpleTerrainStageMayReadUniformsAndNormals() throws IOException {
        runs("gbuffers_terrain", Map.of("gbuffers_terrain.fsh", WORLD_FRAGMENT, "gbuffers_terrain.vsh", """
                #version 120
                uniform float frameTimeCounter;
                attribute vec4 mc_Entity; varying vec2 uv; varying vec4 tint;
                void main() {
                    float tangent = sin(frameTimeCounter) * step(0.5, mc_Entity.x);
                    uv = gl_MultiTexCoord0.xy;
                    tint = gl_Color * (0.5 + 0.5 * gl_Normal.y);
                    gl_Position = gl_ModelViewProjectionMatrix * (gl_Vertex + vec4(0.0, tangent, 0.0, 0.0));
                }
                """));
    }

    /** GL pads the attribute's two values to the type the stage reads. */
    @Test
    void aStageMayReadTheSpriteCentreInAnyFloatType() throws IOException {
        String vertex = """
                #version 120
                attribute vec3 mc_midTexCoord;
                varying vec2 uv;
                varying vec4 tint;
                void main() {
                    uv = gl_MultiTexCoord0.xy - (gl_TextureMatrix[0] * vec4(mc_midTexCoord, 1.0)).xy;
                    tint = gl_Color;
                    gl_Position = ftransform();
                }
                """;
        for (String program : List.of("gbuffers_terrain", "gbuffers_water", "gbuffers_entities", "shadow")) {
            runs(program, Map.of(program + ".vsh", vertex, program + ".fsh", WORLD_FRAGMENT));
        }
    }

    @Test
    void aVertexStageMayUseStageNamesAndPointSize() throws IOException {
        String vertex = """
                #version 120
                varying vec2 uv;
                varying vec4 tint;
                void main() {
                    vec4 geometry = gl_Vertex;
                    uv = gl_MultiTexCoord0.xy;
                    tint = gl_Color;
                    gl_PointSize = 1.0;
                    gl_Position = gl_ModelViewProjectionMatrix * geometry;
                }
                """;
        runs("gbuffers_entities", Map.of("gbuffers_entities.vsh", vertex, "gbuffers_entities.fsh", WORLD_FRAGMENT));
    }

    /** A shared include declares a sampler the vertex stage never reads, and a member and a local of its name. */
    @Test
    void aVertexStageMayNameThingsLikeASampler() throws IOException {
        runs("gbuffers_entities", Map.of("gbuffers_entities.fsh", WORLD_FRAGMENT, "gbuffers_entities.vsh", """
                #version 120
                uniform sampler2D specular;
                struct Hit { vec4 specular; };
                varying vec2 uv;
                varying vec4 tint;
                vec4 shine() { vec4 specular = vec4(0.5); return specular; }
                void main() {
                    Hit hit = Hit(shine());
                    uv = gl_MultiTexCoord0.xy;
                    tint = gl_Color * hit.specular;
                    gl_Position = ftransform();
                }
                """));
    }

    /** CTR VCR's "Hard" mode writes 16f, which GLSL has no such literal for. */
    @Test
    void aFloatMayHaveNoPoint() throws IOException {
        post("""
                #version 120
                varying vec2 uv;
                void main() { gl_FragData[0] = vec4(1f + mod(floor(uv.x * 16f), 512), 0.0, 0.0, 1.0); }
                """, "");
    }

    @Test
    void aFloatMayHaveNoPointBetweenTheVertexAndTheFragmentStage() throws IOException {
        String vertex = """
                #version 430 compatibility
                out vec2 uv;
                void main() { uv = gl_MultiTexCoord0.xy; gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex; }
                """;
        String fragment = """
                #version 430 compatibility
                uniform sampler2D gtexture;
                in vec2 uvOut;
                void main() { gl_FragData[0] = texture(gtexture, uvOut); }
                """;
        runs("shadow", Map.of("shadow.vsh", vertex, "shadow.gsh", """
                #version 430 compatibility
                layout(triangles) in;
                layout(triangle_strip, max_vertices = 3) out;
                in vec2 uv[];
                out vec2 uvOut;
                void main() {
                    for (int i = 0; i < 3; i++) {
                        uvOut = uv[i] * 2f;
                        gl_Position = gl_in[i].gl_Position;
                        EmitVertex();
                    }
                    EndPrimitive();
                }
                """, "shadow.fsh", fragment));
        runs("gbuffers_hand", Map.of("shaders.properties", "iris.features.optional=TESSELATION_SHADERS\n",
                "gbuffers_hand.vsh", vertex, "gbuffers_hand.tcs", """
                #version 430 compatibility
                layout(vertices = 3) out;
                in vec2 uv[];
                out vec2 uvTc[];
                void main() {
                    gl_out[gl_InvocationID].gl_Position = gl_in[gl_InvocationID].gl_Position;
                    uvTc[gl_InvocationID] = uv[gl_InvocationID];
                    gl_TessLevelOuter[0] = 1f; gl_TessLevelOuter[1] = 1f; gl_TessLevelOuter[2] = 1f;
                    gl_TessLevelInner[0] = 1f;
                }
                """, "gbuffers_hand.tes", """
                #version 430 compatibility
                layout(triangles) in;
                in vec2 uvTc[];
                out vec2 uvOut;
                void main() {
                    gl_Position = gl_TessCoord.x * gl_in[0].gl_Position + gl_TessCoord.y * gl_in[1].gl_Position
                            + gl_TessCoord.z * gl_in[2].gl_Position;
                    uvOut = (gl_TessCoord.x * uvTc[0] + gl_TessCoord.y * uvTc[1] + gl_TessCoord.z * uvTc[2]) * 2f;
                }
                """, "gbuffers_hand.fsh", fragment));
    }

    /** LBR-Enhanced declares its attributes above the split between its stages. */
    @Test
    void aFragmentStageMayDeclareAnAttribute() throws IOException {
        String split = """
                #version 120
                varying vec2 uv; varying vec4 tint;
                attribute vec4 at_tangent;
                """;
        runs("gbuffers_entities", Map.of("gbuffers_entities.vsh", split + """
                void main() { uv = gl_MultiTexCoord0.xy; tint = gl_Color * at_tangent; gl_Position = ftransform(); }
                """, "gbuffers_entities.fsh", split + """
                uniform sampler2D texture;
                void main() { gl_FragData[0] = texture2D(texture, uv) * tint; }
                """));
    }

    @Test
    void aGeometryStageMaySpaceItsLayoutAndSizeItsTypes() throws IOException {
        runs("shadow", Map.of("shadow.vsh", """
                #version 330 compatibility
                out vec2 corner;
                void main() { corner = gl_MultiTexCoord0.xy; gl_Position = ftransform(); }
                """, "shadow.gsh", """
                #version 330 compatibility
                layout( triangles ) in;
                layout( triangle_strip, max_vertices = 3 ) out;
                in vec2[] corner;
                out vec2 uv;
                void main() {
                    for (int i = 0; i < 3; i++) {
                        uv = corner[i];
                        gl_Position = gl_in[i].gl_Position;
                        EmitVertex();
                    }
                    EndPrimitive();
                }
                """, "shadow.fsh", """
                #version 330 compatibility
                uniform sampler2D gtexture;
                in vec2 uv;
                void main() { gl_FragData[0] = texture(gtexture, uv); }
                """));
    }

    /** Iris warns of a format it does not know and keeps the target's own. */
    @Test
    void aTargetMayNameAnUnknownFormat() throws IOException {
        post("""
                #version 120
                const int colortex1Format = RGB10A2;
                uniform sampler2D colortex0;
                varying vec2 uv;
                /* DRAWBUFFERS:01 */
                void main() { gl_FragData[0] = gl_FragData[1] = texture2D(colortex0, uv); }
                """, "");
    }

    @Test
    void onlyTheLastDrawBufferCommentCounts() throws IOException {
        post(POST_FRAGMENT + "// this pass uses DRAWBUFFERS\n", "");
        post(POST_FRAGMENT + "/* DRAWBUFFERS:0,1 */\n/* RENDERTARGETS: 0, */\n", "");
    }

    /** GL starts a storage block without a binding at 0. */
    @Test
    void aStorageBlockMayLeaveItsBindingOut() throws IOException {
        post("""
                #version 430 compatibility
                layout(std430) buffer Exposure { float exposure; };
                uniform sampler2D colortex0;
                in vec2 uv;
                void main() { gl_FragData[0] = texture(colortex0, uv) * exposure; }
                """, "bufferObject.0=1024\n");
    }

    /** The word after the size is the file the buffer starts from, not a block's name. */
    @Test
    void aStorageBufferMayStartFromAPackFile() throws IOException {
        post("""
                #version 430 compatibility
                layout(std430, binding = 4) readonly buffer NoiseLayout { uint noise[]; };
                uniform sampler2D colortex0;
                in vec2 uv;
                void main() { gl_FragData[0] = texture(colortex0, uv) * float(noise[3]); }
                """, "bufferObject.4=1024 data/noise.bin\n");
    }

    /** Iris keeps its own wetness, and leaves a value built from a name it does not know at 0. */
    @Test
    void aCustomUniformMayTakeAServedNameOrReadAnUnknownOne() throws IOException {
        post("""
                #version 120
                uniform sampler2D colortex0;
                uniform float wetness;
                uniform float puddles;
                uniform float missing;
                uniform float builtOnMissing;
                varying vec2 uv;
                void main() {
                    gl_FragData[0] = texture2D(colortex0, uv) * (wetness + puddles + missing + builtOnMissing);
                }
                """, """
                uniform.float.wetness=rainStrength * 2.0
                uniform.float.puddles=wetness * 0.5
                uniform.float.missing=someNewerIrisUniform + 1.0
                uniform.float.builtOnMissing=missing * 2.0
                """);
    }

    /** Iris sets none of these, so each reads 0. */
    @Test
    void aUniformNothingSetsReadsZeroWhateverItsType() throws IOException {
        post("""
                #version 330 compatibility
                uniform sampler2D colortex0;
                uniform float u_time;
                uniform uvec2 tiles;
                uniform mat3 basis;
                uniform bvec2 flags;
                in vec2 uv;
                void main() {
                    vec3 turned = basis * vec3(uv, u_time);
                    gl_FragData[0] = texture(colortex0, uv + vec2(tiles)) + vec4(turned, flags.x ? 1.0 : 0.0);
                }
                """, "");
    }
}
