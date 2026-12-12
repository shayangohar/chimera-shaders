// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.engine_room.flywheel.api.model.Mesh;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

/** A baked mesh learns which block each run of its vertices came from. */
final class BakedBlocksTest {
    private final Object buffer = new Object();

    private static void tessellate(Object buffer, int block, float x, int... quads) {
        BakedBlocks.begin(block, new Matrix4f().translation(x, 0, 0));
        try {
            for (int vertices : quads) {
                BakedBlocks.wrote(buffer, new int[vertices * IQuadTransformer.STRIDE], null, 1, 1, 1, false);
            }
        } finally {
            BakedBlocks.end();
        }
    }

    @Test
    void consecutiveQuadsOfABlockAreOneRun() {
        tessellate(buffer, 7, 2, 4, 4);
        tessellate(buffer, 9, 3, 4);
        Mesh mesh = Fixtures.mesh(0, 12);
        BakedBlocks.meshed(buffer, mesh);
        BakedBlocks.Runs runs = BakedBlocks.of(mesh);
        assertArrayEquals(new int[] {8, 12}, runs.ends());
        assertArrayEquals(new int[] {7, 9}, runs.blocks());
        assertArrayEquals(new float[] {2.5F, 0.5F, 0.5F, 3.5F, 0.5F, 0.5F}, runs.centres());
    }

    @Test
    void cornerBrightnessAndTintSurviveBufferReuseAndDarkCorners() {
        int[] quad = new int[4 * IQuadTransformer.STRIDE];
        for (int i = 0; i < 4; i++) quad[i * IQuadTransformer.STRIDE + IQuadTransformer.COLOR] = 0x804080FF;
        float[] shade = {0, 0.5F, 0.8F, 1.0004F};
        BakedBlocks.begin(7, new Matrix4f());
        try {
            BakedBlocks.wrote(buffer, quad, shade, 1, 0.5F, 1, true);
            shade[0] = 1;
            BakedBlocks.wrote(buffer, quad, null, 1, 0.5F, 0.25F, false);
        } finally {
            BakedBlocks.end();
        }
        Mesh mesh = Fixtures.mesh(0, 8);
        BakedBlocks.meshed(buffer, mesh);
        BakedBlocks.Runs runs = BakedBlocks.of(mesh);
        assertArrayEquals(new int[] {8}, runs.ends());
        assertArrayEquals(new int[] {0x004040FF, 0x7F4040FF, 0xCC4040FF, 0xFF4040FF,
                0xFF3F7FFF, 0xFF3F7FFF, 0xFF3F7FFF, 0xFF3F7FFF}, runs.separateAo());
    }

    @Test
    void aMeshBakedWithoutBlocksHasNone() {
        tessellate(buffer, BakedBlocks.NONE, 0, 4);
        Mesh mesh = Fixtures.mesh(0, 4);
        BakedBlocks.meshed(buffer, mesh);
        assertNull(BakedBlocks.of(mesh));
    }

    @Test
    void runsThatMissVerticesAreDropped() {
        tessellate(buffer, 7, 0, 4);
        Mesh mesh = Fixtures.mesh(0, 8);
        BakedBlocks.meshed(buffer, mesh);
        assertNull(BakedBlocks.of(mesh), "something wrote vertices the hooks did not see");
    }
}
