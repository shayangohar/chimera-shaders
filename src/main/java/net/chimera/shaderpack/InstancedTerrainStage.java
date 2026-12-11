// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.regex.Pattern;

/**
 * A converted terrain or water vertex stage made to draw instances: it reads globals where it read Chimera's terrain
 * vertex, and the stage put in front of it fills them. The position comes camera-relative, not from chunk offsets
 * and the section in the instance index, and the texture coordinate comes unpacked; the other inputs keep their
 * packed forms and the preamble's helpers decode them as before.
 */
public final class InstancedTerrainStage {
    /** What the stage in front declares and fills, besides the terrain inputs themselves. */
    public static final String POSITION = "chimeraInstancedPosition";
    public static final String TEXTURE = "chimeraInstancedTexCoord";

    /** The terrain preamble's inputs; a converted stage keeps no others. */
    private static final Pattern INPUT = Pattern.compile("(?m)^layout\\(location = \\d+\\) in \\w+ in\\w+;\\n");
    private static final int LEGACY_INPUTS = 5;
    private static final int MODERN_INPUTS = 8;

    private InstancedTerrainStage() {
    }

    /** @throws IllegalStateException when {@code vertex} is not a converted terrain stage */
    public static String fedByGlobals(String vertex) {
        long inputs = INPUT.matcher(vertex).results().count();
        if (inputs != LEGACY_INPUTS && inputs != MODERN_INPUTS) {
            throw new IllegalStateException("not a terrain vertex stage: " + inputs + " terrain inputs");
        }
        String fed = INPUT.matcher(vertex).replaceAll("");
        fed = replaceFunction(fed, "vec3 chimeraWorldPosition() {", "    return " + POSITION + ";\n");
        return replaceFunction(fed, "vec4 chimeraTexCoord0Value() {", "    return vec4(" + TEXTURE + ", 0.0, 1.0);\n");
    }

    /** The preamble's function opened by {@code signature}, which closes at the next line holding only a brace. */
    private static String replaceFunction(String source, String signature, String body) {
        int start = source.indexOf(signature);
        int end = start < 0 ? -1 : source.indexOf("\n}\n", start);
        if (end < 0 || source.indexOf(signature, start + 1) >= 0) {
            throw new IllegalStateException("the terrain preamble's " + signature + " is not there once");
        }
        return source.substring(0, start) + signature + "\n" + body + source.substring(end + 1);
    }
}
