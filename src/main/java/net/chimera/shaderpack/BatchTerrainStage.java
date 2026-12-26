// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

/**
 * A converted terrain or water vertex stage made to draw the block batches a mod builds itself, on EXTENDED_BLOCK.
 * What it read from Chimera's terrain vertex it reads from globals ({@link InstancedTerrainStage}), which take the
 * batch's own values: the position already stands beside the camera. As in Iris, the batch has no block id, and
 * at_midBlock counts from the world's origin.
 */
public final class BatchTerrainStage {
    /** Unused once the position is the batch's own, and in front of all that reads the globals. */
    private static final String SECTION_OFFSET = GlslVertexPreambles.function("vec3 chimeraSectionOffset() {");
    private static final String BATCH = """
            layout(location = 0) in vec3 chimeraBatchPosition;
            layout(location = 1) in vec4 chimeraBatchColor;
            layout(location = 2) in vec2 chimeraBatchTexCoord;
            layout(location = 3) in ivec2 chimeraBatchLight;
            layout(location = 4) in vec3 chimeraBatchNormal;
            layout(location = 6) in vec2 chimeraBatchMidTexCoord;
            layout(location = 7) in vec4 chimeraBatchTangent;

            vec3 chimeraBatchUnitNormal() {
                float lengthSquared = dot(chimeraBatchNormal, chimeraBatchNormal);
                return lengthSquared > 1.0e-8 ? chimeraBatchNormal * inversesqrt(lengthSquared) : vec3(0.0, 1.0, 0.0);
            }

            // square to the normal; with none left, terrain's reference axis
            vec4 chimeraBatchUnitTangent(vec3 normal) {
                vec3 tangent = chimeraBatchTangent.xyz - normal * dot(normal, chimeraBatchTangent.xyz);
                if (!(dot(tangent, tangent) > 1.0e-8)) {
                    tangent = cross(abs(normal.y) < 0.999 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0), normal);
                }
                return vec4(normalize(tangent), chimeraBatchTangent.w < 0.0 ? -1.0 : 1.0);
            }

            // Iris's packed at_midBlock with an emission of -1
            int chimeraBatchMidBlock() {
                ivec3 offset = ivec3((0.5 - chimeraBatchPosition) * 64.0) & 0xFF;
                return offset.x | offset.y << 8 | offset.z << 16 | 0xFF << 24;
            }

            vec3 chimeraInstancedPosition = chimeraBatchPosition;
            vec2 chimeraInstancedTexCoord = chimeraBatchTexCoord;
            ivec4 inPositionLight = ivec4(0, 0, 0, chimeraBatchLight.x & 0xFF | (chimeraBatchLight.y & 0xFF) << 8);
            vec4 inColor = chimeraBatchColor;
            // reads as Iris's -1, no block
            int inEntity = 0;
            uvec2 inMidTexCoord = uvec2(round(clamp(chimeraBatchMidTexCoord, 0.0, 1.0) * 32768.0));
            int inMidBlock = chimeraBatchMidBlock();
            vec3 chimeraInstancedNormal = chimeraBatchUnitNormal();
            vec4 chimeraInstancedTangent = chimeraBatchUnitTangent(chimeraInstancedNormal);
            """;

    private BatchTerrainStage() {
    }

    /** @throws IllegalStateException when {@code vertex} is not a converted terrain stage */
    public static String of(String vertex) {
        return GlslVertexPreambles.replaceOnce(InstancedTerrainStage.fedByGlobals(vertex), SECTION_OFFSET, BATCH);
    }
}
