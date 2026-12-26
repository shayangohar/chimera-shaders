// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.shaderpack.ObjectMotionOutput.Stages;

import java.util.Map;

/**
 * A converted terrain program made to tell whether it draws vertices where they stand, give or take a plant's sway and
 * a pixel of jitter. Hidden terrain is found by where it stands, so a program that bends the world, or draws it into
 * a corner of the target, has to draw all of it. The program's own code runs unchanged on real vertices; each is then
 * compared with its plain place, and none is drawn.
 */
public final class PlacedTerrainStage {
    /** What the storage buffer holds: what is allowed, then what was found. */
    public static final int BUFFER_BYTES = 8 * Integer.BYTES;
    /** The word that is not 0 once a vertex was out of place: 1 for that, 2 for in depth alone. */
    public static final int FOUND_OFFSET = 4 * Integer.BYTES;
    /** The word that counts the vertices compared, so that none out of place says something. */
    public static final int COMPARED_OFFSET = 5 * Integer.BYTES;
    private static final String ENTRY = "chimeraPlacedMain";

    private PlacedTerrainStage() {}

    /**
     * {@code vertex} reporting to the storage buffer at {@code binding}, with a fragment stage that draws nothing.
     * The buffer starts with what is allowed: blocks, clip space across and up, and depth for rounding.
     */
    public static Stages of(String vertex, int binding) {
        return new Stages(GlslTokenRewriter.replaceIdentifiers(vertex, Map.of("main", ENTRY)) + """

                layout(std430, binding = %d) buffer ChimeraPlaced {
                    float chimeraAllowedBlocks;
                    float chimeraAllowedX;
                    float chimeraAllowedY;
                    float chimeraAllowedDepth;
                    uint chimeraOutOfPlace;
                    uint chimeraCompared;
                };
                void main() {
                    %s();
                    vec4 chimeraAt = gl_Position;
                    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
                    vec4 chimeraPlain = MVP * vec4(chimeraWorldPosition(), 1.0);
                    // a section with a vertex this near always draws
                    if (chimeraPlain.z <= 0.0 || chimeraPlain.w <= 0.0) return;
                    mat4 chimeraRows = transpose(MVP);
                    vec4 chimeraOff = abs(chimeraAt - chimeraPlain);
                    // along the view's own axes, which are at right angles: the length is how far it moved
                    vec2 chimeraJitter = vec2(chimeraAllowedX, chimeraAllowedY) * chimeraPlain.w;
                    vec3 chimeraMoved = vec3(max(chimeraOff.xy - chimeraJitter, 0.0)
                            / vec2(length(chimeraRows[0].xyz), length(chimeraRows[1].xyz)), chimeraOff.w);
                    // clip z follows w but for the near plane's distance
                    vec3 chimeraAway = chimeraRows[3].xyz;
                    float chimeraSlope = dot(chimeraRows[2].xyz, chimeraAway) / dot(chimeraAway, chimeraAway);
                    float chimeraNear = chimeraRows[2].w - chimeraSlope * chimeraRows[3].w;
                    // by differences, which rounding hardly touches
                    float chimeraNearer = chimeraSlope * (chimeraAt.w - chimeraPlain.w)
                            - (chimeraAt.z - chimeraPlain.z);
                    // as much nearer as moving that many blocks would make it
                    float chimeraAllowedNearer = abs(chimeraNear) * chimeraAllowedBlocks / chimeraPlain.w
                            + chimeraAllowedDepth * chimeraPlain.w;
                    uint chimeraFound = 0u;
                    // written so that a NaN is out of place too, which max may drop
                    if (!(length(chimeraMoved) <= chimeraAllowedBlocks) || !all(lessThan(chimeraOff, vec4(1e9)))) {
                        chimeraFound |= 1u;
                    }
                    if (!(chimeraNearer <= chimeraAllowedNearer)) chimeraFound |= 2u;
                    if (chimeraFound != 0u) atomicOr(chimeraOutOfPlace, chimeraFound);
                    atomicAdd(chimeraCompared, 1u);
                }
                """.formatted(binding, ENTRY), """
                #version 460
                void main() {
                    discard;
                }
                """);
    }
}
