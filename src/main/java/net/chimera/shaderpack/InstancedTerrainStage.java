// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.Arrays;
import java.util.List;

/**
 * A converted terrain or water vertex stage made to draw instances: it reads globals where it read Chimera's terrain
 * vertex, and the stage put in front of it fills them. The position comes camera-relative, not from chunk offsets
 * and the section in the instance index, and the texture coordinate comes unpacked; the other inputs keep their
 * packed forms and the preamble's helpers decode them as before. The text edited is the preamble's own.
 */
public final class InstancedTerrainStage {
    private static final List<String> INPUTS = inputs(GlslVertexPreambles.TERRAIN_VERTEX_PREAMBLE);
    /** The modern preamble's, after the legacy ones. */
    private static final List<String> MODERN_INPUTS = inputs(GlslVertexPreambles.MODERN_TERRAIN_VERTEX_PREAMBLE)
            .stream().filter(input -> !INPUTS.contains(input)).toList();
    private static final String POSITION = function("vec3 chimeraWorldPosition() {");
    private static final String TEXTURE = function("vec4 chimeraTexCoord0Value() {");

    private InstancedTerrainStage() {
    }

    /** @throws IllegalStateException when {@code vertex} is not a converted terrain stage */
    public static String fedByGlobals(String vertex) {
        String fed = vertex;
        List<String> inputs = vertex.contains(MODERN_INPUTS.get(0)) ? MODERN_INPUTS : List.of();
        for (String input : INPUTS) fed = GlslVertexPreambles.replaceOnce(fed, input, "");
        for (String input : inputs) fed = GlslVertexPreambles.replaceOnce(fed, input, "");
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

    /** The legacy preamble's function opened by {@code signature}, up to the line holding only its closing brace. */
    private static String function(String signature) {
        String preamble = GlslVertexPreambles.TERRAIN_VERTEX_PREAMBLE;
        int start = preamble.indexOf(signature);
        return preamble.substring(start, preamble.indexOf("\n}\n", start) + 3);
    }
}
