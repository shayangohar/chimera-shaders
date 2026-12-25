// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.vertex.TerrainFaces;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** From the worker's vertex order through to VkDrawIndexedIndirectCommand. */
final class TerrainBatchesTest {
    @Test
    void distanceUsesTheNearestPaddedCornerAndAnIndependentHeightLimit() {
        assertTrue(TerrainBatches.withinDistance(8, 8, 8, 16));
        assertTrue(TerrainBatches.withinDistance(-160.99, 176.99, 8, 160));
        assertFalse(TerrainBatches.withinDistance(177, 8, 8, 160));
        assertFalse(TerrainBatches.withinDistance(8, -161, 8, 160));
        assertFalse(TerrainBatches.withinDistance(8, 8, -161, 160));
        // 96 and 128 blocks from the padded corner put the camera exactly on the 160-block radius
        assertFalse(TerrainBatches.withinDistance(-97, 8, 145, 160));
        assertTrue(TerrainBatches.withinDistance(-97, 8, 144.99, 160));
    }

    @Test
    void bothSidesStayWithinSodiumsMarginAndOnlyTheNearSideBeyondIt() {
        assertEquals(0b1111111, TerrainFaces.mask(0, 0, 0));
        assertEquals(0b1111111, TerrainFaces.mask(-2, -2, -2));
        assertEquals(0b1111111, TerrainFaces.mask(18, 18, 18));
        assertEquals(0b1000111, TerrainFaces.mask(19, 19, 19));
        assertEquals(0b1111000, TerrainFaces.mask(-3, -3, -3));
        assertEquals(0b1010101, TerrainFaces.mask(19, -3, 19));
    }

    @Test
    void windingGroupsQuadsInSodiumOrderAndKeepsEachVertexIntact() {
        var faces = new TerrainFaces();
        for (int i = 0; i < 6; i++) quad(faces, i, i % 3, i < 3, 0.5f);
        // a diagonal plant, a light block written without vertex(), a protruding face, then another east face
        for (int i = 0; i < 4; i++) faces.vertex(24 + i, i >> 1, i & 1, i >> 1);
        quad(faces, 8, 1, false, 16.25f);
        quad(faces, 9, 0, false, 1);
        for (int stride : new int[]{20, 32, 48}) {
            int bytes = 4 * stride;
            ByteBuffer source = ByteBuffer.allocateDirect(10 * bytes);
            ByteBuffer target = ByteBuffer.allocateDirect(source.capacity());
            for (int i = 0; i < source.capacity(); i++) source.put(i, (byte) (i * 31 + i / bytes));
            int[] ends = faces.copy(source, target, bytes);
            assertArrayEquals(new int[]{2, 3, 4, 5, 6, 7, 10}, ends);
            int[] order = {3, 9, 4, 5, 0, 1, 2, 6, 7, 8};
            for (int i = 0; i < order.length; i++) {
                assertEquals(source.slice(order[i] * bytes, bytes), target.slice(i * bytes, bytes));
            }
        }
        faces.clear();
        assertArrayEquals(new int[]{0, 0, 0, 0, 0, 0, 1},
                faces.copy(ByteBuffer.allocate(80), ByteBuffer.allocate(80), 80));
    }

    /** Whoever sees a face is on the side it faces, so the plane furthest that way is the nearest. */
    @Test
    void eachFacingDrawsItsNearestBlocksFirst() {
        float[] planes = {2, 14.25f, 0, 8, 16};
        assertArrayEquals(new int[]{4, 1, 3, 0, 2}, order(false, planes));
        assertArrayEquals(new int[]{2, 0, 3, 1, 4}, order(true, planes));
    }

    /** Depth can't tell them apart from afar, and the later of two equals shows. */
    @Test
    void whatLiesOnASurfaceStillFollowsIt() {
        float texel = 1 / 16f;
        // an overlay in the plane, a carpet, a path under one, a slab under one, and planes a rounding short
        float[][] pairs = {{5, 5}, {5, 5 + texel}, {5 - texel, 5 + texel}, {5.5f, 5.5f + texel},
                {Math.nextDown(5f), 5 + texel}, {Math.nextDown(5.5f), 5.5f + texel}};
        for (float[] pair : pairs) {
            assertArrayEquals(new int[]{2, 3, 0, 1}, order(false, pair[0], pair[1], 9, 9));
            assertArrayEquals(new int[]{2, 3, 0, 1}, order(true, 16 - pair[0], 16 - pair[1], 7, 7));
        }
    }

    /** The order quads with these planes are drawn in, the same along every axis. */
    private static int[] order(boolean reverse, float... planes) {
        int[] first = null;
        for (int axis = 0; axis < 3; axis++) {
            var faces = new TerrainFaces();
            ByteBuffer source = ByteBuffer.allocate(planes.length * 4);
            for (int i = 0; i < planes.length; i++) {
                quad(faces, i, axis, reverse, planes[i]);
                source.putInt(i);
            }
            ByteBuffer target = ByteBuffer.allocate(source.capacity());
            int group = reverse ? axis + 3 : axis;
            assertEquals(planes.length, faces.copy(source.flip(), target, 4)[group]);
            int[] order = new int[planes.length];
            target.asIntBuffer().get(order);
            if (first == null) first = order;
            assertArrayEquals(first, order);
        }
        return first;
    }

    private static void quad(TerrainFaces faces, int index, int axis, boolean reverse, float plane) {
        float[] pos = new float[3];
        pos[axis] = plane;
        for (int i = 0; i < 4; i++) {
            int corner = reverse ? 3 - i : i;
            pos[(axis + 1) % 3] = corner == 1 || corner == 2 ? 1 : 0;
            pos[(axis + 2) % 3] = corner >> 1;
            faces.vertex(4 * index + i, pos[0], pos[1], pos[2]);
        }
    }

    @Test
    void everyVisibleQuadAppearsOnceAndAdjacentRunsCoalesceEvenAcrossEmptyGroups() {
        ByteBuffer commands = ByteBuffer.allocate(4 * 20);
        var batch = new TerrainBatches(commands);
        int[] ends = new int[7];
        for (int present = 0; present < 128; present++) {
            for (int i = 0; i < 7; i++) ends[i] = 2 * Integer.bitCount(present & ((2 << i) - 1));
            for (int mask = 0; mask < 128; mask++) {
                commands.clear();
                batch.section(ends, mask, ends[6] * 6, -1, 73, 123);
                commands.flip();
                int covered = 0;
                int last = -1;
                while (commands.hasRemaining()) {
                    int quads = commands.getInt() / 6;
                    assertEquals(1, commands.getInt());
                    assertEquals(0, commands.getInt());
                    int start = (commands.getInt() - 73) / 4;
                    assertEquals(123, commands.getInt());
                    if (start <= last) throw new AssertionError("overlapping or adjacent draws");
                    last = start + quads;
                    covered |= ((1 << quads) - 1) << start;
                }
                int expected = 0;
                for (int i = 0; i < 7; i++) {
                    if ((present & mask & 1 << i) != 0) expected |= 3 << (ends[i] - 2);
                }
                assertEquals(expected, covered);
            }
        }
    }

    @Test
    void aFullAreaFitsAndAnUnsplitMeshKeepsItsOriginalDraw() {
        ByteBuffer commands = ByteBuffer.allocate(512 * 4 * 20);
        var batch = new TerrainBatches(commands);
        int[] ends = {1, 2, 3, 4, 5, 6, 7};
        for (int i = 0; i < 512; i++) batch.section(ends, TerrainFaces.mask(19, -3, 19), 42, -1, 4, 0);
        assertEquals(commands.capacity(), commands.position());

        commands.clear();
        batch.section(null, 0, 12, -1, 32, 99);
        batch.section(ends, 0, 42, 13, 64, 77);
        int[] values = new int[10];
        commands.flip().asIntBuffer().get(values);
        assertArrayEquals(new int[]{12, 1, 0, 32, 99, 42, 1, 13, 64, 77}, values);
    }
}
