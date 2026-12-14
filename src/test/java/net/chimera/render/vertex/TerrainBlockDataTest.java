// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import net.chimera.shaderpack.TerrainMaterialPlan;
import net.chimera.shaderpack.TerrainVertexInputs;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The block data each terrain vertex carries, as Iris's Sodium terrain writes it: mc_Entity's render
 * type is 0 for a block model and 1 for a fluid (MixinChunkMeshBuildTask.beginBlock).
 */
final class TerrainBlockDataTest {
    /** Every input: the entity word at 16, mid-texture 20, mid-block 24, tangent frame 28. */
    private static final TerrainMaterialPlan PLAN =
            new TerrainMaterialPlan(true, EnumSet.allOf(TerrainVertexInputs.class), List.of());

    @Test
    void blocksAreRenderTypeZeroAndFluidsOne() {
        ChimeraExtVertexBuilder builder = new ChimeraExtVertexBuilder(PLAN);
        assertEquals(ChimeraExtVertexBuilder.BLOCK_RENDER_TYPE, writeEntity(builder)[1],
                "a vertex before any block data reads as a block model");
        builder.setBlockData(12, ChimeraExtVertexBuilder.FLUID_RENDER_TYPE, 0);
        assertEquals(12, writeEntity(builder)[0]);
        assertEquals(1, writeEntity(builder)[1]);
        builder.setBlockData(3, ChimeraExtVertexBuilder.BLOCK_RENDER_TYPE, 0);
        assertEquals(0, writeEntity(builder)[1]);
    }

    /**
     * Iris's voxelizeLightBlocks quad (MixinChunkMeshBuildTask.iris$setLightBlock), UV 0 wrapped to the
     * top word as XHFPTerrainVertex encodes it. The next block's quads take their mid-block offsets again.
     */
    @Test
    void lightBlockQuadIsIrisVoxelQuad() {
        ChimeraExtVertexBuilder builder = new ChimeraExtVertexBuilder(PLAN);
        int stride = PLAN.stride();
        long base = MemoryUtil.nmemCalloc(8, stride);
        try {
            builder.lightBlockQuad(base, 42, 15, 3, 4, 5);
            short corner = (short) (3.25F * 2048.0F - 4.0F * 2048.0F);
            for (int index = 0; index < 4; index++) {
                long ptr = base + (long) index * stride;
                assertEquals(corner, MemoryUtil.memGetShort(ptr), "x of vertex " + index);
                assertEquals((short) (4.25F * 2048.0F - 4.0F * 2048.0F), MemoryUtil.memGetShort(ptr + 2));
                assertEquals((short) (5.25F * 2048.0F - 4.0F * 2048.0F), MemoryUtil.memGetShort(ptr + 4));
                assertEquals((short) (240 << 8 | 240), MemoryUtil.memGetShort(ptr + 6), "block and sky light 15");
                assertEquals(0, MemoryUtil.memGetInt(ptr + 8), "colour");
                assertEquals(32767, MemoryUtil.memGetShort(ptr + 12), "u as Iris's wrapped word reads");
                assertEquals(32767, MemoryUtil.memGetShort(ptr + 14), "v as Iris's wrapped word reads");
                assertEquals(0, MemoryUtil.memGetInt(ptr + 20), "mc_midTexCoord is the raw centroid, 0");
                assertEquals((42 + 1) << 1, MemoryUtil.memGetInt(ptr + 16), "the block's id, a block's word");
                assertEquals(15 << 24, MemoryUtil.memGetInt(ptr + 24), "at_midBlock is the emission alone");
                assertEquals(ChimeraExtVertexBuilder.LIGHT_BLOCK_NORMAL & 0x00FFFFFF,
                        MemoryUtil.memGetInt(ptr + 28) & 0x00FFFFFF, "the zero-area quad keeps Iris's +Z normal");
            }
            builder.setBlockData(7, ChimeraExtVertexBuilder.BLOCK_RENDER_TYPE, 0);
            builder.setBlockPosition(3, 4, 5);
            for (int index = 4; index < 8; index++) {
                builder.vertex(base + (long) index * stride, 3, 4, 5, 0xFFFFFFFF, 0, 0, 0x00F000F0,
                        ChimeraEntityVertexData.pack(0, 1, 0, 0));
            }
            assertEquals(32, (byte) MemoryUtil.memGetInt(base + 4L * stride + 24),
                    "a later block's vertex points at its centre again");
        } finally {
            MemoryUtil.nmemFree(base);
        }
    }

    /**
     * at_midBlock is the offset to the centre of the block being rendered, in 1/64 blocks, then its
     * emission. A centre taken from the vertex names the neighbour on a +X, +Y or +Z face, and a
     * voxelising pack would race the two blocks into one voxel.
     */
    @Test
    void midBlockOffsets() {
        ChimeraExtVertexBuilder builder = new ChimeraExtVertexBuilder(PLAN);
        // a glowstone-like block at section position (4, 7, 9), emission 15
        builder.setBlockData(7, ChimeraExtVertexBuilder.BLOCK_RENDER_TYPE, 15);
        builder.setBlockPosition(4, 7, 9);
        // its +X face lies on x = 5, the boundary with block (5, 7, 9)
        float[][] eastFace = {{5, 8, 10}, {5, 7, 10}, {5, 7, 9}, {5, 8, 9}};
        int[][] words = write(builder, PLAN.stride(), eastFace);
        for (int index = 0; index < 4; index++) {
            float[] vertex = eastFace[index];
            for (int axis = 0; axis < 3; axis++) {
                float centre = vertex[axis] + words[index][axis] / 64.0F;
                assertTrue(centre == new float[] {4.5F, 7.5F, 9.5F}[axis],
                        "vertex " + index + " axis " + axis + " points at " + centre + ", not its block's centre");
            }
            assertTrue(words[index][3] == 15, "vertex " + index + " lost the block's emission: " + words[index][3]);
        }
        // a torch-like model inside the block keeps the exact offset Iris computes
        builder.setBlockData(9, ChimeraExtVertexBuilder.BLOCK_RENDER_TYPE, 7);
        float[][] post = {{4.4375F, 7.625F, 9.4375F}, {4.4375F, 7, 9.4375F},
                {4.5625F, 7, 9.5625F}, {4.5625F, 7.625F, 9.5625F}};
        int[][] postWords = write(builder, PLAN.stride(), post);
        assertTrue(postWords[0][0] == 4 && postWords[0][1] == -8 && postWords[0][2] == 4 && postWords[0][3] == 7,
                "inner model offset differs from Iris: " + Arrays.toString(postWords[0]));
    }

    /** Writes one quad and returns each vertex's at_midBlock bytes, signed as the shader reads them. */
    private static int[][] write(ChimeraExtVertexBuilder builder, int stride, float[][] corners) {
        long base = MemoryUtil.nmemCalloc(4, stride);
        try {
            for (int index = 0; index < 4; index++) {
                float[] c = corners[index];
                builder.vertex(base + (long) index * stride, c[0], c[1], c[2], 0xFFFFFFFF,
                        index >= 2 ? 1 : 0, index == 1 || index == 2 ? 1 : 0, 0x00F000F0,
                        ChimeraEntityVertexData.pack(1, 0, 0, 0));
            }
            int[][] result = new int[4][4];
            for (int index = 0; index < 4; index++) {
                int word = MemoryUtil.memGetInt(base + (long) index * stride + 24);
                for (int lane = 0; lane < 4; lane++) result[index][lane] = (byte) (word >>> (lane * 8));
            }
            return result;
        } finally {
            MemoryUtil.nmemFree(base);
        }
    }

    /** A layout carries only the inputs its pack reads, in order after the host's 16 bytes. */
    @Test
    void layoutCarriesOnlyTheInputsRead() {
        TerrainMaterialPlan midBlock = new TerrainMaterialPlan(true, Set.of(TerrainVertexInputs.MID_BLOCK), List.of());
        assertEquals(16, TerrainMaterialPlan.legacy().stride());
        assertEquals(20, midBlock.stride());
        ChimeraExtVertexBuilder builder = new ChimeraExtVertexBuilder(midBlock);
        builder.setBlockData(7, ChimeraExtVertexBuilder.BLOCK_RENDER_TYPE, 15);
        builder.setBlockPosition(4, 7, 9);
        float[][] eastFace = {{5, 8, 10}, {5, 7, 10}, {5, 7, 9}, {5, 8, 9}};
        long base = MemoryUtil.nmemCalloc(4, midBlock.stride());
        try {
            for (int index = 0; index < 4; index++) {
                float[] c = eastFace[index];
                builder.vertex(base + (long) index * midBlock.stride(), c[0], c[1], c[2], 0xFFFFFFFF, 0, 0,
                        0x00F000F0, ChimeraEntityVertexData.pack(1, 0, 0, 0));
            }
            // vertex 0 sits half a block past the centre on every axis
            int half = -32 & 0xFF;
            assertEquals(15 << 24 | half << 16 | half << 8 | half,
                    MemoryUtil.memGetInt(base + 16), "at_midBlock follows the host's bytes");
        } finally {
            MemoryUtil.nmemFree(base);
        }
    }

    /** Writes one vertex and returns its (material id, render type), decoded as the shader reads the word. */
    private static int[] writeEntity(ChimeraExtVertexBuilder builder) {
        long base = MemoryUtil.nmemCalloc(1, PLAN.stride());
        try {
            builder.vertex(base, 0, 0, 0, 0xFFFFFFFF, 0, 0, 0x00F000F0, ChimeraEntityVertexData.pack(0, 1, 0, 0));
            int word = MemoryUtil.memGetInt(base + 16);
            return new int[] {(word >> 1) - 1, word & 1};
        } finally {
            MemoryUtil.nmemFree(base);
        }
    }
}
