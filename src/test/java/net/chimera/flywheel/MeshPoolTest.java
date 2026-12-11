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
    private final MeshPool pool = new MeshPool();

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
        int written = MeshPool.VERTEX_BYTES - 2 * Float.BYTES;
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
            MeshPool.widen(from, to, us.length, true);
            assertEquals(102, MemoryUtil.memGetFloat(to + 2L * MeshPool.VERTEX_BYTES), "the vertex itself is kept");
            assertEquals(0.5F, centre(to, 3, 0));
            assertEquals(1, centre(to, 3, 1));
            assertEquals(0.25F, centre(to, 4, 1), "a quad cut short is its own");
            MeshPool.widen(from, to, us.length, false);
            assertEquals(2, centre(to, 2, 1), "outside quads, a vertex's own");
        } finally {
            MemoryUtil.nmemFree(from);
            MemoryUtil.nmemFree(to);
        }
        assertEquals(MeshPool.VERTEX_BYTES, MeshPool.FORMAT.getVertexSize());
    }

    private static float centre(long vertices, int vertex, int axis) {
        return MemoryUtil.memGetFloat(vertices + (long) vertex * MeshPool.VERTEX_BYTES + MeshPool.VERTEX_BYTES
                - 2 * Float.BYTES + axis * Float.BYTES);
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
