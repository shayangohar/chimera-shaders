// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The terrain vertex's optional words after the host's 16 bytes, each at a fixed location. A pack's chunk vertices
 * carry only those its terrain, water and shadow stages read, as Iris's FormatAnalyzer keeps the live ones.
 */
public enum TerrainVertexInputs {
    ENTITY(3, "inEntity", List.of("chimeraMcEntityValue"), """
            layout(location = 3) in int inEntity;

            // Iris's packed mc_Entity: the block id plus one, shifted up, and 1 for a fluid
            vec2 chimeraMcEntityValue() {
                return vec2(float((inEntity >> 1) - 1), float(inEntity & 1));
            }

            """),
    MID_TEX_COORD(4, "inMidTexCoord", List.of("chimeraMidTexCoordValue", "chimeraMidTexCoordRawValue"), """
            layout(location = 4) in uvec2 inMidTexCoord;

            vec2 chimeraMidTexCoordValue() {
                return vec2(inMidTexCoord) / 32768.0;
            }

            uvec2 chimeraMidTexCoordRawValue() {
                return inMidTexCoord;
            }

            """),
    MID_BLOCK(5, "inMidBlock", List.of("chimeraMidBlockRawValue", "chimeraMidBlockValue"), """
            layout(location = 5) in int inMidBlock;

            ivec4 chimeraMidBlockRawValue() {
                return ivec4(
                        bitfieldExtract(inMidBlock, 0, 8),
                        bitfieldExtract(inMidBlock, 8, 8),
                        bitfieldExtract(inMidBlock, 16, 8),
                        bitfieldExtract(inMidBlock, 24, 8));
            }

            // Iris's at_midBlock: four unnormalised signed bytes, the offset from the vertex to its
            // block's centre in 1/64 blocks, then the block's light emission; packs divide by 64
            vec4 chimeraMidBlockValue() {
                return vec4(chimeraMidBlockRawValue());
            }

            """),
    TANGENT(6, "inTangent", List.of("chimeraTangentValue", "chimeraNormalValue"), """
            layout(location = 6) in vec4 inTangent;

            // Iris's at_tangent from the quad's UVs, stored as a turn around the normal plus
            // handedness in the normal word's spare byte (TerrainTangentCodec); 0 is the plain
            // reference tangent
            vec4 chimeraTangentValue() {
                vec3 normal = normalize(inTangent.xyz);
                vec3 axis = abs(normal.y) < 0.999
                        ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0);
                vec3 reference = normalize(cross(axis, normal));
                int code = int(round(inTangent.w * 127.0));
                if (code == 0) return vec4(reference, 1.0);
                float angle = 6.28318530718 * float(abs(code) - 1) / 64.0;
                vec3 tangent = cos(angle) * reference + sin(angle) * cross(normal, reference);
                return vec4(tangent, code < 0 ? -1.0 : 1.0);
            }

            vec3 chimeraNormalValue() {
                return normalize(inTangent.xyz);
            }

            """);

    private final int location;
    private final String input;
    private final List<String> helpers;
    private final String section;

    TerrainVertexInputs(int location, String input, List<String> helpers, String section) {
        this.location = location;
        this.input = input;
        this.helpers = helpers;
        this.section = section;
    }

    public int location() {
        return location;
    }

    /** The declaration and its helpers, as the preambles carry them. */
    String section() {
        return section;
    }

    /** A converted stage and the inputs it declares. */
    public record Trimmed(String source, Set<TerrainVertexInputs> inputs) {
    }

    /** {@code source} without the input sections nothing else in it reads, and the inputs it still declares. */
    public static Trimmed trim(String source) {
        String rest = source;
        for (TerrainVertexInputs input : values()) rest = rest.replace(input.section, "");
        String trimmed = source;
        Set<TerrainVertexInputs> declared = EnumSet.noneOf(TerrainVertexInputs.class);
        for (TerrainVertexInputs input : values()) {
            if (!input.readIn(rest)) trimmed = trimmed.replace(input.section, "");
            // an edited section stays, so its input counts
            if (GlslTokenRewriter.containsIdentifier(trimmed, input.input)) declared.add(input);
        }
        return new Trimmed(trimmed, Collections.unmodifiableSet(declared));
    }

    private boolean readIn(String text) {
        if (GlslTokenRewriter.containsIdentifier(text, input)) return true;
        for (String helper : helpers) {
            if (GlslTokenRewriter.containsIdentifier(text, helper)) return true;
        }
        return false;
    }
}
