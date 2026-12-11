// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.engine_room.flywheel.api.model.Mesh;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

/** A baked mesh learns which block each run of its vertices came from. */
final class BakedBlocksTest {
    private final Object buffer = new Object();

    private static void tessellate(Object buffer, int block, float x, int... quads) {
        BakedBlocks.begin(block, new Matrix4f().translation(x, 0, 0));
        try {
            for (int vertices : quads) BakedBlocks.wrote(buffer, vertices);
        } finally {
            BakedBlocks.end();
        }
    }

    @Test
    void consecutiveQuadsOfABlockAreOneRun() {
        tessellate(buffer, 7, 2, 4, 4);
        tessellate(buffer, 9, 3, 4);
        BakedBlocks.built(buffer, true);
        Mesh mesh = Fixtures.mesh(0, 12);
        BakedBlocks.meshed(mesh);
        BakedBlocks.Runs runs = BakedBlocks.of(mesh);
        assertArrayEquals(new int[] {8, 12}, runs.ends());
        assertArrayEquals(new int[] {7, 9}, runs.blocks());
        assertArrayEquals(new float[] {2.5F, 0.5F, 0.5F, 3.5F, 0.5F, 0.5F}, runs.centres());
        assertEquals(0, runs.find(7));
        assertEquals(1, runs.find(8));
    }

    @Test
    void aMeshBakedWithoutBlocksHasNone() {
        tessellate(buffer, BakedBlocks.NONE, 0, 4);
        BakedBlocks.built(buffer, true);
        Mesh mesh = Fixtures.mesh(0, 4);
        BakedBlocks.meshed(mesh);
        assertNull(BakedBlocks.of(mesh));
    }

    @Test
    void runsThatMissVerticesAreDropped() {
        tessellate(buffer, 7, 0, 4);
        BakedBlocks.built(buffer, true);
        Mesh mesh = Fixtures.mesh(0, 8);
        BakedBlocks.meshed(mesh);
        assertNull(BakedBlocks.of(mesh), "something wrote vertices the hooks did not see");
    }

    @Test
    void anEmptyBufferHandsNothingOn() {
        tessellate(buffer, 7, 0, 4);
        BakedBlocks.built(buffer, false);
        Mesh mesh = Fixtures.mesh(0, 4);
        BakedBlocks.meshed(mesh);
        assertNull(BakedBlocks.of(mesh));
    }
}
