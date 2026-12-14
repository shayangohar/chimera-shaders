// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A converted terrain stage keeps only the inputs it reads, as Iris's FormatAnalyzer keeps the live ones. */
final class TerrainVertexInputsTest {
    private static String stage(String body) {
        return "#version 460\n" + GlslVertexPreambles.MODERN_TERRAIN_VERTEX_PREAMBLE + body;
    }

    @Test
    void unreadInputsGoWithTheirHelpers() {
        TerrainVertexInputs.Trimmed trimmed = TerrainVertexInputs.trim(stage("""
                void main() {
                    gl_Position = chimeraFtransform() + vec4(chimeraNormalValue(), 0.0);
                }
                """));
        assertEquals(Set.of(TerrainVertexInputs.TANGENT), trimmed.inputs());
        assertTrue(trimmed.source().contains("layout(location = 6) in vec4 inTangent;"));
        for (String gone : new String[] {"inEntity", "inMidTexCoord", "inMidBlock", "chimeraMcEntityValue",
                "chimeraMidBlockRawValue"}) {
            assertFalse(trimmed.source().contains(gone), gone);
        }
    }

    @Test
    void aHelperKeepsTheHelpersItCalls() {
        TerrainVertexInputs.Trimmed trimmed = TerrainVertexInputs.trim(stage("""
                void main() {
                    gl_Position = chimeraFtransform() + chimeraMidBlockValue() * vec4(chimeraMcEntityValue(), 0, 0);
                }
                """));
        assertEquals(EnumSet.of(TerrainVertexInputs.ENTITY, TerrainVertexInputs.MID_BLOCK), trimmed.inputs());
        assertTrue(trimmed.source().contains("ivec4 chimeraMidBlockRawValue() {"));
    }

    @Test
    void anEditedSectionStaysAndCounts() {
        String edited = stage("void main() {}\n").replace("return vec2(inMidTexCoord) / 32768.0;",
                "return vec2(inMidTexCoord) * (1.0 / 32768.0);");
        TerrainVertexInputs.Trimmed trimmed = TerrainVertexInputs.trim(edited);
        assertEquals(Set.of(TerrainVertexInputs.MID_TEX_COORD), trimmed.inputs());
        assertTrue(trimmed.source().contains("in uvec2 inMidTexCoord;"));
    }

    @Test
    void anotherStageIsLeftAlone() {
        String entity = "#version 450\nlayout(location = 0) in vec3 Position;\nvoid main() {}\n";
        TerrainVertexInputs.Trimmed trimmed = TerrainVertexInputs.trim(entity);
        assertEquals(entity, trimmed.source());
        assertTrue(trimmed.inputs().isEmpty());
    }
}
