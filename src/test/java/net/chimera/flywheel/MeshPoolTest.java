// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.api.model.IndexSequence;
import dev.engine_room.flywheel.api.model.Mesh;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/** The pool packs each mesh once and tells its draws where it landed. */
final class MeshPoolTest {
    /** Block 7 is the pack's 42 and gives off light 3; the ids change when {@code version} does. */
    private static final class Ids implements BlockIds {
        Object version = new Object();

        @Override
        public int id(int block) {
            return block == 7 ? 42 : -1;
        }

        @Override
        public int emission(int block) {
            return 3;
        }

        @Override
        public Object version() {
            return version;
        }
    }

    private final Ids ids = new Ids();
    private final MeshPool pool = new MeshPool(ids);

    @AfterEach
    void free() {
        pool.delete();
    }

    private float x(int vertex) {
        return MemoryUtil.memGetFloat(pool.vertexData() + (long) vertex * MeshPool.VERTEX_BYTES);
    }

    @Test
    void meshesPackOneAfterAnother() {
        MeshPool.Entry first = pool.acquire(Fixtures.mesh(100, 4));
        MeshPool.Entry second = pool.acquire(Fixtures.mesh(200, 3));
        assertFalse(first.drawable(), "not packed yet");
        pool.flush();
        assertEquals(0, first.baseVertex());
        assertEquals(4, second.baseVertex());
        assertEquals(7L * MeshPool.VERTEX_BYTES, pool.vertexBytes());
        assertEquals(100, x(0));
        assertEquals(103, x(3));
        assertEquals(200, x(4));
        assertTrue(first.drawable() && second.drawable());
    }

    @Test
    void aMeshIsPackedOnceHoweverManyDrawsShareIt() {
        Mesh mesh = Fixtures.mesh(100, 4);
        MeshPool.Entry entry = pool.acquire(mesh);
        assertSame(entry, pool.acquire(mesh));
        pool.flush();
        long version = pool.version();
        pool.release(entry);
        pool.flush();
        assertEquals(version, pool.version(), "one draw still holds it");
        assertEquals(4L * MeshPool.VERTEX_BYTES, pool.vertexBytes());
        pool.release(entry);
        pool.flush();
        assertEquals(0, pool.vertexBytes());
        assertFalse(entry.drawable());
    }

    @Test
    void releasingAMeshMovesTheOnesAfterIt() {
        MeshPool.Entry first = pool.acquire(Fixtures.mesh(100, 4));
        MeshPool.Entry second = pool.acquire(Fixtures.mesh(200, 3));
        pool.flush();
        long version = pool.version();
        pool.release(first);
        pool.flush();
        assertEquals(0, second.baseVertex());
        assertEquals(200, x(0));
        assertTrue(pool.version() > version);
    }

    @Test
    void eachVertexCarriesItsQuadsTextureCentre() {
        int written = MeshPool.FLYWHEEL_BYTES;
        float[] us = {0, 1, 1, 0, 0.5F};
        float[] vs = {0, 0, 2, 2, 0.25F};
        long from = MemoryUtil.nmemCalloc(us.length, written);
        long to = MemoryUtil.nmemCalloc(us.length, MeshPool.VERTEX_BYTES);
        try {
            for (int i = 0; i < us.length; i++) {
                MemoryUtil.memPutFloat(from + (long) i * written, 100 + i);
                MemoryUtil.memPutFloat(from + (long) i * written + 16, us[i]);
                MemoryUtil.memPutFloat(from + (long) i * written + 20, vs[i]);
            }
            MeshPool.widen(from, to, us.length, true, null, ids);
            assertEquals(102, MemoryUtil.memGetFloat(to + 2L * MeshPool.VERTEX_BYTES), "the vertex itself is kept");
            assertEquals(0.5F, centre(to, 3, 0));
            assertEquals(1, centre(to, 3, 1));
            assertEquals(0.25F, centre(to, 4, 1), "a quad cut short is its own");
            MeshPool.widen(from, to, us.length, false, null, ids);
            assertEquals(2, centre(to, 2, 1), "outside quads, a vertex's own");
        } finally {
            MemoryUtil.nmemFree(from);
            MemoryUtil.nmemFree(to);
        }
        assertEquals(MeshPool.VERTEX_BYTES, MeshPool.FORMAT.getVertexSize());
    }

    private static float centre(long vertices, int vertex, int axis) {
        return MemoryUtil.memGetFloat(vertices + (long) vertex * MeshPool.VERTEX_BYTES + MeshPool.FLYWHEEL_BYTES
                + axis * Float.BYTES);
    }

    @Test
    void eachVertexCarriesItsBlock() {
        int written = MeshPool.FLYWHEEL_BYTES;
        float[][] corners = {{0, 0, 0}, {1, 0, 0}, {1, 1, 1}, {0, 1, 0}, {5, 5, 5}};
        long from = MemoryUtil.nmemCalloc(corners.length, written);
        long to = MemoryUtil.nmemCalloc(corners.length, MeshPool.VERTEX_BYTES);
        try {
            for (int i = 0; i < corners.length; i++) {
                for (int axis = 0; axis < 3; axis++) {
                    MemoryUtil.memPutFloat(from + (long) i * written + axis * 4L, corners[i][axis]);
                }
            }
            BakedBlocks.Runs runs = new BakedBlocks.Runs(new int[] {4, 5}, new int[] {7, BakedBlocks.NONE},
                    new float[] {0.5F, 0.5F, 0.5F, 0, 0, 0});
            MeshPool.widen(from, to, corners.length, true, runs, ids);
            assertEquals(42, block(to, 0), "the pack's id");
            assertEquals(0x03202020, midBlock(to, 0), "half a block to the centre on each axis, then the light");
            assertEquals(0x032020E0, midBlock(to, 1), "the way back on x, in the first byte");
            assertEquals(0x03E0E0E0, midBlock(to, 2));
            assertEquals(-1, block(to, 4), "no block");
            assertEquals(0, midBlock(to, 4));
            MeshPool.widen(from, to, corners.length, true, null, ids);
            assertEquals(-1, block(to, 0), "a mesh baked without blocks");
        } finally {
            MemoryUtil.nmemFree(from);
            MemoryUtil.nmemFree(to);
        }
    }

    private static int block(long vertices, int vertex) {
        return MemoryUtil.memGetShort(vertices + (long) vertex * MeshPool.VERTEX_BYTES + MeshPool.FLYWHEEL_BYTES
                + 2L * Float.BYTES);
    }

    private static int midBlock(long vertices, int vertex) {
        return MemoryUtil.memGetInt(vertices + (long) vertex * MeshPool.VERTEX_BYTES + MeshPool.FLYWHEEL_BYTES
                + 2L * Float.BYTES + Integer.BYTES);
    }

    @Test
    void newBlockIdsRepackTheVertices() {
        pool.acquire(Fixtures.mesh(100, 4));
        pool.flush();
        long version = pool.version();
        pool.flush();
        assertEquals(version, pool.version(), "nothing changed");
        ids.version = new Object();
        pool.flush();
        assertTrue(pool.version() > version, "another pack's ids");
    }

    @Test
    void meshesWithTheSameSequenceShareIndices() {
        IndexSequence quads = (address, count) -> {
            for (int i = 0; i < count; i++) MemoryUtil.memPutInt(address + i * 4L, 1000 + i);
        };
        MeshPool.Entry small = pool.acquire(Fixtures.mesh(0, 4, 6, quads));
        MeshPool.Entry large = pool.acquire(Fixtures.mesh(0, 8, 12, quads));
        MeshPool.Entry counted = pool.acquire(Fixtures.mesh(0, 3));
        pool.flush();
        assertEquals(small.firstIndex(), large.firstIndex());
        assertEquals((12 + 3) * 4L, pool.indexBytes(), "the larger count of the shared sequence, plus the other");
        assertEquals(1011, MemoryUtil.memGetInt(pool.indexData() + (small.firstIndex() + 11) * 4L));
        assertEquals(2, MemoryUtil.memGetInt(pool.indexData() + (counted.firstIndex() + 2) * 4L));
    }
}
