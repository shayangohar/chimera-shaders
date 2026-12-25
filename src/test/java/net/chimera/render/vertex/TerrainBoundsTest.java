// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** The bounds a section's draws carry hold every vertex, or say that they are not known. */
final class TerrainBoundsTest {
    @Test
    void boundsHoldEveryVertexRoundedOutward() {
        TerrainFaces faces = quad(1, 2, 3, 4.01F, 19.99F, -11.99F);
        assertArrayEquals(new float[]{1, 2, -12, 4.125F, 20, 3}, corners(faces.bounds()));
        faces.clear(true);
        assertEquals(TerrainBounds.NONE, faces.bounds(), "nothing is left of the last section");
    }

    @Test
    void whatCouldBeAnywhereIsNotKnown() {
        assertEquals(TerrainBounds.NONE, quad(0, 0, 0, Float.NaN, 1, 1).bounds());
        assertEquals(TerrainBounds.NONE, quad(0, 0, 0, 1, Float.POSITIVE_INFINITY, 1).bounds());
        assertEquals(TerrainBounds.NONE, quad(0, 0, 0, 1, 1, 20).bounds(), "past the format, which wraps");
        assertEquals(TerrainBounds.NONE, quad(0, -12.01F, 0, 1, 1, 1).bounds());
        TerrainFaces faces = quad(0, 0, 0, 1, 1, 0);
        assertNotEquals(TerrainBounds.NONE, faces.bounds());
        faces.copy(ByteBuffer.allocate(32), ByteBuffer.allocate(32), 16);
        assertEquals(TerrainBounds.NONE, faces.bounds(), "a second quad was written past vertex()");
    }

    @Test
    void nothingIsMeasuredUnlessAsked() {
        TerrainFaces faces = new TerrainFaces();
        faces.clear(false);
        for (int i = 0; i < 4; i++) faces.vertex(i, i % 2, i / 2, 0);
        assertEquals(TerrainBounds.NONE, faces.bounds());
        assertArrayEquals(new float[]{-16, -16, -16, 32, 32, 32}, corners(TerrainBounds.known(faces.bounds())));
    }

    @Test
    void aUnionHoldsBoth() {
        Random random = new Random(2);
        for (int i = 0; i < 1000; i++) {
            float[] a = box(random);
            float[] b = box(random);
            float[] both = new float[6];
            for (int field = 0; field < 6; field++) {
                both[field] = field < 3 ? Math.min(a[field], b[field]) : Math.max(a[field], b[field]);
            }
            assertArrayEquals(both, corners(TerrainBounds.union(pack(a), pack(b))));
        }
    }

    private static TerrainFaces quad(float lowX, float lowY, float lowZ, float highX, float highY, float highZ) {
        TerrainFaces faces = new TerrainFaces();
        faces.clear(true);
        faces.vertex(0, lowX, lowY, lowZ);
        faces.vertex(1, highX, lowY, lowZ);
        faces.vertex(2, highX, highY, highZ);
        faces.vertex(3, lowX, highY, highZ);
        return faces;
    }

    /** In eighths, which pack exactly. */
    private static float[] box(Random random) {
        float[] box = new float[6];
        for (int axis = 0; axis < 3; axis++) {
            box[axis] = random.nextInt(-96, 64) / 8F;
            box[axis + 3] = box[axis] + random.nextInt(96) / 8F;
        }
        return box;
    }

    private static long pack(float[] box) {
        return TerrainBounds.pack(box[0], box[1], box[2], box[3], box[4], box[5]);
    }

    /** As the shader unpacks them. */
    private static float[] corners(long bounds) {
        float[] corners = new float[6];
        for (int field = 0; field < 6; field++) {
            corners[field] = (bounds >>> field / 3 * 32 + field % 3 * 10 & 511) / 8F - 16;
        }
        return corners;
    }
}
