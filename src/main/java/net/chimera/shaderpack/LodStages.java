// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.chimera.render.shader.ChimeraShaderLoader;

/**
 * What Iris's Distant Horizons patch serves a program's stages, and the vertex stage made to read LODs. A LOD has a
 * position, colour, light, one of six normals and a material; every other input reads what GL gives an unfed one.
 */
public final class LodStages {
    /** The storage buffers {@link #drawn} adds: quad records, block models and section origins. */
    public static final int BUFFERS = 3;
    private static final String QUADS = "/assets/chimera/dh/lod_vertex.glsl";
    private static final String BOXES = "/assets/chimera/dh/lod_box.glsl";
    /** What the vertex stage reads, constant until {@link #drawn} puts Distant Horizons' records behind it. */
    private static final String INPUTS = """
            const vec3 chimeraLodPosition = vec3(0.0);
            const vec4 chimeraLodColor = vec4(1.0);
            const vec2 chimeraLodLight = vec2(0.0);
            const vec3 chimeraLodNormal = vec3(0.0, 1.0, 0.0);
            const int chimeraLodMaterial = 0;
            """;
    private static final String DRAWN_INPUTS = """
            ChimeraLodVertex chimeraLod = %s();
            const vec3 CHIMERA_LOD_NORMALS[6] = vec3[6](vec3(0.0, -1.0, 0.0), vec3(0.0, 1.0, 0.0),
                    vec3(0.0, 0.0, -1.0), vec3(0.0, 0.0, 1.0), vec3(-1.0, 0.0, 0.0), vec3(1.0, 0.0, 0.0));
            vec3 chimeraLodPosition = chimeraLod.position;
            vec4 chimeraLodColor = chimeraLod.color;
            vec2 chimeraLodLight = chimeraLod.light;
            // a block's model too has one of the six, as Iris gives packs its face's
            vec3 chimeraLodNormal = CHIMERA_LOD_NORMALS[min(chimeraLod.normalIndex, 5u)];
            int chimeraLodMaterial = int(chimeraLod.material);
            """;
    static final String PREAMBLE = INPUTS + """
            int dhMaterialId = chimeraLodMaterial;

            vec4 chimeraVertexValue() {
                return vec4(chimeraLodPosition, 1.0);
            }

            vec4 chimeraColorValue() {
                return chimeraLodColor;
            }

            vec4 chimeraTexCoord0Value() {
                return vec4(0.0, 0.0, 0.0, 1.0);
            }

            // block light, then sky light, already at the lightmap's texel centres
            vec4 chimeraTexCoord1Value() {
                return vec4((chimeraLodLight + 0.5) / 16.0, 0.0, 1.0);
            }

            vec3 chimeraNormalValue() {
                return chimeraLodNormal;
            }

            """;
    /** The block texture of newer Iris versions, which Iris 1.8.14 lacks; a pack that asks is told there is none. */
    private static final Map<String, String> TEXTURE_FUNCTIONS = Map.of(
            "dh_hasTexture", "bool dh_hasTexture() { return false; }\n",
            "dh_sampleTexture", "vec4 dh_sampleTexture() { return vec4(0.0); }\n");

    private LodStages() {
    }

    /** {@code source}, a stage of a LOD program, reading the matrices and inputs Iris gives it, before planning. */
    static String served(String source, boolean vertexStage, boolean shadow) {
        String projection = shadow ? "shadowProjection" : "dhProjection";
        String modelView = shadow ? "shadowModelView" : "gbufferModelView";
        String result = vertexStage ? HostLayoutVertexBridge.unboundAttributes(source, name -> true) : source;
        // Iris's light coordinates need no matrix, so each is the identity
        result = result.replaceAll("\\bgl_TextureMatrix\\s*\\[\\s*\\d+\\s*\\]", "mat4(1.0)")
                .replaceAll("\\bftransform\\s*\\(\\s*\\)", "(" + projection + " * " + modelView + " * gl_Vertex)");
        result = GlslTokenRewriter.replaceIdentifiers(result, Map.of("gl_ProjectionMatrix", projection,
                "gl_ModelViewMatrix", modelView,
                "gl_ModelViewProjectionMatrix", "(" + projection + " * " + modelView + ")",
                "gl_NormalMatrix", shadow ? "mat3(transpose(shadowModelViewInverse))"
                        : "mat3(" + UniformRegistry.NORMAL_MATRIX + ")",
                "gl_MultiTexCoord3", "vec4(0.0, 0.0, 0.0, 1.0)"));
        for (Map.Entry<String, String> function : TEXTURE_FUNCTIONS.entrySet()) {
            if (GlslTokenRewriter.containsIdentifier(result, function.getKey())) {
                result = IrisCoreProfile.insertAfterHeader(result, function.getValue());
            }
        }
        return withMatrices(result, List.of(projection, modelView,
                shadow ? "shadowModelViewInverse" : UniformRegistry.NORMAL_MATRIX));
    }

    /** {@code source} declaring each of the matrices it reads and does not declare itself. */
    private static String withMatrices(String source, List<String> matrices) {
        Set<String> declared = GlslDeclarations.variables(GlslTree.parse(source)).stream()
                .filter(variable -> variable.qualified("uniform")).map(GlslDeclarations.Variable::name)
                .collect(Collectors.toSet());
        StringBuilder added = new StringBuilder();
        for (String matrix : matrices) {
            if (!declared.contains(matrix) && GlslTokenRewriter.containsIdentifier(source, matrix)) {
                added.append("uniform mat4 ").append(matrix).append(";\n");
            }
        }
        return added.isEmpty() ? source : IrisCoreProfile.insertAfterHeader(source, added.toString());
    }

    /**
     * A converted LOD vertex stage that reads Distant Horizons' quads from the storage buffers at {@code firstBinding}
     * and the two after it.
     *
     * @throws IllegalStateException when {@code vertex} is no converted LOD stage
     */
    public static String drawn(String vertex, int firstBinding) {
        return drawn(vertex, firstBinding, "", "chimera_lodVertex");
    }

    /** The same for dh_generic's boxes, clouds and beacon beams among them, from the same three buffers. */
    public static String drawnAsBoxes(String vertex, int firstBinding) {
        return drawn(vertex, firstBinding, ChimeraShaderLoader.loadAsset(BOXES), "chimera_lodBoxVertex");
    }

    private static String drawn(String vertex, int firstBinding, String reader, String read) {
        return GlslVertexPreambles.replaceOnce(vertex, INPUTS, "#define CHIMERA_DH_QUADS " + firstBinding
                + "\n#define CHIMERA_DH_MODELS " + (firstBinding + 1)
                + "\n#define CHIMERA_DH_ORIGINS " + (firstBinding + 2)
                + "\n#define CHIMERA_DH_FULL_FLUIDS\n"
                + ChimeraShaderLoader.loadAsset(QUADS) + reader + DRAWN_INPUTS.formatted(read));
    }
}
