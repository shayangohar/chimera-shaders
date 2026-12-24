// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.List;

/**
 * A converted terrain, water or shadow vertex stage made to draw the sections of Sable's ships. It reads Chimera's
 * terrain vertex as the world's does, then moves position, normal, tangent and block centre by the draw's record, so
 * the pack sees terrain that already stands in the world. Iris gives packs a ship's own space and turns the matrices
 * instead; both agree wherever a pack goes through them. The text edited is the preamble's own.
 */
public final class ShipTerrainStage {
    /** A record: the section's transform to camera-relative space, last frame's, and the ship's light. */
    public static final int RECORD_BYTES = 7 * 4 * Float.BYTES;
    private static final String OFFSET = GlslVertexPreambles.function("vec3 chimeraSectionOffset() {");
    private static final String POSITION = GlslVertexPreambles.function("vec3 chimeraWorldPosition() {");

    private ShipTerrainStage() {
    }

    /**
     * {@code vertex} reading its record from the storage buffer at {@code binding}, by the draw's first instance.
     *
     * @throws IllegalStateException when {@code vertex} is not a converted terrain stage
     */
    public static String of(String vertex, int binding) {
        String moved = GlslVertexPreambles.replaceOnce(vertex, OFFSET, """
                struct ChimeraShipSection {
                    vec4 rows[3];
                    vec4 lastRows[3];
                    vec4 light;
                };
                layout(std430, binding = %d) readonly buffer ChimeraShipSections {
                    ChimeraShipSection chimeraShipSections[];
                };
                vec3 chimeraPlaced(vec4 rows[3], vec4 point) {
                    return vec3(dot(rows[0], point), dot(rows[1], point), dot(rows[2], point));
                }
                vec3 chimeraTurned(vec3 direction) {
                    return chimeraPlaced(chimeraShipSections[gl_InstanceIndex].rows, vec4(direction, 0.0));
                }
                vec4 chimeraSectionPoint() {
                    return vec4(vec3(inPositionLight.xyz) * CHIMERA_POSITION_SCALE, 1.0);
                }
                // where the vertex stood last frame, from this frame's camera
                vec3 chimeraLastWorldPosition() {
                    return chimeraPlaced(chimeraShipSections[gl_InstanceIndex].lastRows, chimeraSectionPoint());
                }
                """.formatted(binding));
        moved = GlslVertexPreambles.replaceOnce(moved, POSITION, """
                vec3 chimeraWorldPosition() {
                    return chimeraPlaced(chimeraShipSections[gl_InstanceIndex].rows, chimeraSectionPoint());
                }
                """);
        // the ship's plot is always under open sky; x is what the sky gives where it flies, y the least block light
        moved = GlslVertexPreambles.replaceOnce(moved, "float(light & 0xFFu), float((light >> 8u) & 0xFFu)",
                "max(float(light & 0xFFu), chimeraShipSections[gl_InstanceIndex].light.y), "
                        + "float((light >> 8u) & 0xFFu) * chimeraShipSections[gl_InstanceIndex].light.x");
        // a stage keeps only the optional inputs it reads (TerrainVertexInputs)
        if (moved.contains(TerrainVertexInputs.TANGENT.section())) {
            moved = turnedTangent(moved);
        }
        return moved.contains(TerrainVertexInputs.MID_BLOCK.section()) ? turnedBlockCentre(moved) : moved;
    }

    private static String turnedTangent(String vertex) {
        String turned = GlslVertexPreambles.replaceOnce(vertex, "return vec4(reference, 1.0);",
                "return vec4(chimeraTurned(reference), 1.0);");
        turned = GlslVertexPreambles.replaceOnce(turned, "return vec4(tangent, code < 0 ? -1.0 : 1.0);",
                "return vec4(chimeraTurned(tangent), code < 0 ? -1.0 : 1.0);");
        return GlslVertexPreambles.replaceOnce(turned, "return normalize(inTangent.xyz);",
                "return chimeraTurned(normalize(inTangent.xyz));");
    }

    /** Packs find a block's centre as gl_Vertex plus at_midBlock / 64, so the offset turns with the position. */
    private static String turnedBlockCentre(String vertex) {
        String turned = GlslVertexPreambles.replaceOnce(vertex, "ivec4 chimeraMidBlockRawValue() {",
                "ivec4 chimeraMidBlockOnShip() {");
        return GlslVertexPreambles.replaceOnce(turned, """
                vec4 chimeraMidBlockValue() {
                    return vec4(chimeraMidBlockRawValue());
                }
                """, """
                vec4 chimeraMidBlockValue() {
                    vec4 offset = vec4(chimeraMidBlockOnShip());
                    return vec4(chimeraTurned(offset.xyz), offset.w);
                }
                ivec4 chimeraMidBlockRawValue() {
                    return ivec4(round(chimeraMidBlockValue()));
                }
                """);
    }

    /**
     * {@code vertex}, a stage {@link #of} made, and {@code fragment} also writing DLSS's object motion at
     * {@code location}: the ship's own, exact for whatever the pack does not sway.
     *
     * @throws IllegalArgumentException when the stages have no varyings to spare
     */
    public static ObjectMotionOutput.Stages withMotion(String vertex, String fragment,
                                                       List<PackDescriptorLayout.Field> hostFields, int location) {
        return ObjectMotionOutput.addToMoved(vertex, fragment, hostFields, location, "chimeraWorldPosition()",
                "chimeraLastWorldPosition()");
    }
}
