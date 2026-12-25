// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** The bounds a section's draws carry hold every vertex, a model far out of its section included. */
final class TerrainBoundsTest {
    @Test
    void boundsHoldEveryVertexRoundedOutward() {
        TerrainFaces faces = new TerrainFaces();
        faces.clear();
        assertEquals(TerrainBounds.NONE, faces.bounds());
        faces.vertex(0, 1, 2, 3);
        faces.vertex(1, 4.01f, 2, 3);
        faces.vertex(2, 4.01f, 2, -11.99f);
        faces.vertex(3, 1, 19.99f, 3);
        long bounds = faces.bounds();
        assertArrayEquals(new float[]{1, 2, -12, 4.0625f, 20, 3}, corners(bounds));
        faces.clear();
        assertEquals(TerrainBounds.NONE, faces.bounds(), "nothing is left of the last section");
    }

    @Test
    void quadsWrittenPastTheVerticesLeaveThemUnknown() {
        TerrainFaces faces = new TerrainFaces();
        faces.clear();
        for (int i = 0; i < 4; i++) faces.vertex(i, i % 2, i / 2, 0);
        assertNotEquals(TerrainBounds.NONE, faces.bounds());
        faces.copy(ByteBuffer.allocate(32), ByteBuffer.allocate(32), 16);
        assertEquals(TerrainBounds.NONE, faces.bounds());
        faces.clear();
        for (int i = 4; i < 8; i++) faces.vertex(i, i % 2, i / 2, 0);
        assertEquals(TerrainBounds.NONE, faces.bounds(), "the first quad was not seen");
    }

    @Test
    void twoLayersTakeBothAndUnknownTakesAll() {
        long low = TerrainBounds.pack(new float[]{0, 0, 0}, new float[]{16, 1, 16});
        long high = TerrainBounds.pack(new float[]{4, -1, 4}, new float[]{5, 17, 5});
        assertArrayEquals(new float[]{0, -1, 0, 16, 17, 16}, corners(TerrainBounds.union(low, high)));
        assertEquals(TerrainBounds.NONE, TerrainBounds.union(low, TerrainBounds.NONE));
        assertArrayEquals(new float[]{-16, -16, -16, 32, 32, 32},
                corners(TerrainBounds.known(TerrainBounds.NONE)));
    }

    private static float[] corners(long bounds) {
        float[] corners = new float[6];
        for (int axis = 0; axis < 3; axis++) {
            corners[axis] = TerrainBounds.low(bounds, axis);
            corners[axis + 3] = TerrainBounds.high(bounds, axis);
        }
        return corners;
    }
}
