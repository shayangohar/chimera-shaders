// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.Arrays;
import java.util.List;

/**
 * A converted terrain or water vertex stage made to draw instances: it reads globals where it read Chimera's terrain
 * vertex, and the stage put in front of it fills them. The position comes camera-relative, not from chunk offsets
 * and the section in the instance index. Texture coordinates and the transformed tangent frame come unpacked.
 * The text edited is the preamble's own.
 */
public final class InstancedTerrainStage {
    private static final List<String> INPUTS = inputs(GlslVertexPreambles.MODERN_TERRAIN_VERTEX_PREAMBLE);
    /** Position, colour and texture: every converted terrain stage declares them. */
    private static final int HOST_INPUTS = 3;
    private static final String POSITION = function("vec3 chimeraWorldPosition() {");
    private static final String TEXTURE = function("vec4 chimeraTexCoord0Value() {");
    private static final String TANGENT = function("vec4 chimeraTangentValue() {");

    private InstancedTerrainStage() {
    }

    /** @throws IllegalStateException when {@code vertex} is not a converted terrain stage */
    public static String fedByGlobals(String vertex) {
        String fed = vertex;
        for (int index = 0; index < INPUTS.size(); index++) {
            String input = INPUTS.get(index);
            // the stage keeps only the optional inputs it reads (TerrainVertexInputs)
            fed = index < HOST_INPUTS ? GlslVertexPreambles.replaceOnce(fed, input, "") : fed.replace(input, "");
        }
        if (fed.contains(TANGENT)) {
            fed = GlslVertexPreambles.replaceOnce(fed, "return normalize(inTangent.xyz);",
                    "return chimeraInstancedNormal;");
            fed = GlslVertexPreambles.replaceOnce(fed, TANGENT, """
                    vec4 chimeraTangentValue() {
                        return chimeraInstancedTangent;
                    }
                    """);
        }
        fed = GlslVertexPreambles.replaceOnce(fed, POSITION, """
                vec3 chimeraWorldPosition() {
                    return chimeraInstancedPosition;
                }
                """);
        return GlslVertexPreambles.replaceOnce(fed, TEXTURE, """
                vec4 chimeraTexCoord0Value() {
                    return vec4(chimeraInstancedTexCoord, 0.0, 1.0);
                }
                """);
    }

    private static List<String> inputs(String preamble) {
        return Arrays.stream(preamble.split("(?<=\n)")).filter(line -> line.startsWith("layout(location = ")
                && line.contains(") in ")).toList();
    }

    /** The preamble's function opened by {@code signature}, up to the line holding only its closing brace. */
    private static String function(String signature) {
        String preamble = GlslVertexPreambles.MODERN_TERRAIN_VERTEX_PREAMBLE;
        int start = preamble.indexOf(signature);
        return preamble.substring(start, preamble.indexOf("\n}\n", start) + 3);
    }
}
