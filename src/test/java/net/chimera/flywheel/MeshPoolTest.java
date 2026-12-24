// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.api.model.IndexSequence;
import dev.engine_room.flywheel.api.model.Mesh;
import dev.engine_room.flywheel.lib.vertex.FullVertexView;
import net.chimera.render.vertex.ChimeraEntityVertexData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/** The pool packs each mesh once and tells its draws where it landed. */
final class MeshPoolTest {
    private final Fixtures.Ids ids = new Fixtures.Ids();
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
        pool.release(entry);
        pool.flush();
        assertEquals(4L * MeshPool.VERTEX_BYTES, pool.vertexBytes());
    }

    /** A chest's lid takes its own mesh each time it opens. */
    @Test
    void aReleasedMeshKeepsItsPlaceUntilARepack() {
        Mesh lid = Fixtures.mesh(100, 4);
        MeshPool.Entry entry = pool.acquire(lid);
        pool.flush();
        pool.release(entry);
        pool.flush();
        assertSame(entry, pool.acquire(lid));
        pool.flush();
        assertEquals(4L * MeshPool.VERTEX_BYTES, pool.vertexBytes(), "taking it again packs nothing");
        assertTrue(entry.drawable());
        pool.release(entry);
        pool.acquire(Fixtures.mesh(200, 3));
        pool.flush();
        assertEquals(3L * MeshPool.VERTEX_BYTES, pool.vertexBytes());
        assertFalse(entry.drawable());
    }

    @Test
    void newMeshesLeaveTheOthersInPlaceUntilMostAreReleased() {
        MeshPool.Entry first = pool.acquire(Fixtures.mesh(100, 8));
        MeshPool.Entry second = pool.acquire(Fixtures.mesh(200, 3));
        pool.flush();
        int layout = pool.vertexLayout();
        pool.release(first);
        MeshPool.Entry third = pool.acquire(Fixtures.mesh(300, 6));
        pool.flush();
        assertEquals(layout, pool.vertexLayout());
        assertEquals(8, second.baseVertex());
        assertEquals(11, third.baseVertex());
        assertEquals(300, x(11));

        pool.release(third);
        pool.acquire(Fixtures.mesh(400, 4));
        pool.flush();
        assertTrue(pool.vertexLayout() != layout, "14 released, 7 held");
        assertEquals(0, second.baseVertex());
        assertEquals(200, x(0));
        assertEquals(400, x(3));
        assertFalse(third.drawable());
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
            var view = new FullVertexView();
            view.ptr(from);
            view.vertexCount(us.length);
            pool.widen(view, to, true);
            assertEquals(102, MemoryUtil.memGetFloat(to + 2L * MeshPool.VERTEX_BYTES), "the vertex itself is kept");
            assertEquals(0.5F, centre(to, 3, 0));
            assertEquals(1, centre(to, 3, 1));
            assertEquals(0.25F, centre(to, 4, 1), "a quad cut short is its own");
            pool.widen(view, to, false);
            assertEquals(2, centre(to, 2, 1), "outside quads, a vertex's own");
        } finally {
            MemoryUtil.nmemFree(from);
            MemoryUtil.nmemFree(to);
        }
        assertEquals(MeshPool.VERTEX_BYTES, MeshPool.FORMAT.getVertexSize());
    }

    /** Light smoothed at the corners misses what falls between them on a wider face. */
    @Test
    void aFaceNoWiderThanABlockIsMarkedForCornerLight() {
        assertTrue(narrow(1, 1, true));
        assertTrue(narrow(0.25F, 1.0005F, true), "a model's rounding");
        assertFalse(narrow(1, 1.5F, true));
        assertFalse(narrow(3, 0.1F, true));
        assertFalse(narrow(1, 1, false), "corners that make no quad");
    }

    private boolean narrow(float width, float height, boolean quads) {
        long from = MemoryUtil.nmemCalloc(4, MeshPool.FLYWHEEL_BYTES);
        long to = MemoryUtil.nmemCalloc(4, MeshPool.VERTEX_BYTES);
        try {
            var view = new FullVertexView();
            view.ptr(from);
            view.vertexCount(4);
            for (int i = 0; i < 4; i++) {
                view.x(i, 100 + (i == 1 || i == 2 ? width : 0));
                view.y(i, i > 1 ? height : 0);
            }
            pool.widen(view, to, quads);
            int marked = 0;
            for (int i = 0; i < 4; i++) {
                marked += MemoryUtil.memGetByte(to + (long) i * MeshPool.VERTEX_BYTES + MeshPool.NARROW_OFFSET);
            }
            assertTrue(marked == 0 || marked == 4 * 127, "every corner alike");
            return marked > 0;
        } finally {
            MemoryUtil.nmemFree(from);
            MemoryUtil.nmemFree(to);
        }
    }

    @Test
    void aTriangleStoredAsAQuadCountsItsRepeatedCornerOnce() {
        // Create's water wheel is an OBJ of triangles; NeoForge repeats each one's last corner
        float[] uvs = {0, 0, 0.75F, 0, 0, 0.75F, 0, 0.75F};
        long from = MemoryUtil.nmemCalloc(4, MeshPool.FLYWHEEL_BYTES);
        long to = MemoryUtil.nmemCalloc(4, MeshPool.VERTEX_BYTES);
        try {
            for (int i = 0; i < 4; i++) {
                MemoryUtil.memPutFloat(from + (long) i * MeshPool.FLYWHEEL_BYTES + 16, uvs[i * 2]);
                MemoryUtil.memPutFloat(from + (long) i * MeshPool.FLYWHEEL_BYTES + 20, uvs[i * 2 + 1]);
            }
            var view = new FullVertexView();
            view.ptr(from);
            view.vertexCount(4);
            pool.widen(view, to, true);
            assertEquals(0.25F, centre(to, 0, 0));
            assertEquals(0.25F, centre(to, 3, 1));
        } finally {
            MemoryUtil.nmemFree(from);
            MemoryUtil.nmemFree(to);
        }
    }

    private static float centre(long vertices, int vertex, int axis) {
        return MemoryUtil.memGetFloat(vertices + (long) vertex * MeshPool.VERTEX_BYTES + MeshPool.FLYWHEEL_BYTES
                + axis * Float.BYTES);
    }

    @Test
    void theTangentFollowsRotatedAndMirroredUvsOnEachQuad() {
        var view = new FullVertexView();
        view.vertexCount(13);
        view.ptr(MemoryUtil.nmemCalloc(view.vertexCount(), MeshPool.FLYWHEEL_BYTES));
        long to = MemoryUtil.nmemCalloc(view.vertexCount(), MeshPool.VERTEX_BYTES);
        try {
            for (int i = 0; i < 12; i++) {
                int x = i % 4 == 1 || i % 4 == 2 ? 1 : 0;
                int y = i % 4 >= 2 ? 1 : 0;
                view.x(i, x);
                view.y(i, y);
                // U runs up on both quads, V changes sign on the second, the third has no UV area
                view.u(i, i < 8 ? y : 0);
                view.v(i, i < 4 ? x : i < 8 ? 1 - x : 0);
            }
            view.normalX(1, 1);
            pool.widen(view, to, true);
            int up = ChimeraEntityVertexData.pack(0, 1, 0, 1);
            int mirrored = ChimeraEntityVertexData.pack(0, 1, 0, -1);
            for (int i = 0; i < 4; i++) {
                assertEquals(up, tangent(to, i));
                assertEquals(mirrored, tangent(to, 4 + i));
                assertEquals(ChimeraEntityVertexData.fallbackTangent(0, 0, 1), tangent(to, 8 + i));
            }
            assertEquals(127, MemoryUtil.memGetByte(to + 34), "the face fills a missing normal");
            assertEquals(127, MemoryUtil.memGetByte(to + MeshPool.VERTEX_BYTES + 32), "a smooth normal survives");
            assertEquals(ChimeraEntityVertexData.FLAT_TANGENT, tangent(to, 12), "an incomplete quad");
            pool.widen(view, to, false);
            assertEquals(ChimeraEntityVertexData.FLAT_TANGENT, tangent(to, 0), "unrelated vertices");
        } finally {
            MemoryUtil.nmemFree(view.ptr());
            MemoryUtil.nmemFree(to);
        }
    }

    private static int tangent(long vertices, int vertex) {
        return MemoryUtil.memGetInt(vertices + (long) vertex * MeshPool.VERTEX_BYTES + MeshPool.TANGENT_OFFSET);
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
                    new float[] {0.5F, 0.5F, 0.5F, 0, 0, 0}, new int[] {0x007F20FF, 1, 2, 3, 4});
            MeshPool.writeBlocks(from, to, corners.length, runs, ids);
            assertEquals(0x007F20FF, MemoryUtil.memGetInt(to + MeshPool.SEPARATE_AO_OFFSET));
            assertEquals(42, block(to, 0), "the pack's id");
            assertEquals(0x03202020, midBlock(to, 0), "half a block to the centre on each axis, then the light");
            assertEquals(0x032020E0, midBlock(to, 1), "the way back on x, in the first byte");
            assertEquals(0x03E0E0E0, midBlock(to, 2));
            assertEquals(-1, block(to, 4), "no block");
            assertEquals(0, midBlock(to, 4));
            MemoryUtil.memPutInt(from + 12, 0x33114477);
            MeshPool.writeBlocks(from, to, corners.length, null, ids);
            assertEquals(0xFF114477, MemoryUtil.memGetInt(to + MeshPool.SEPARATE_AO_OFFSET));
            assertEquals(-1, block(to, 0), "a mesh baked without blocks");
        } finally {
            MemoryUtil.nmemFree(from);
            MemoryUtil.nmemFree(to);
        }
    }

    private static int block(long vertices, int vertex) {
        return MemoryUtil.memGetInt(vertices + (long) vertex * MeshPool.VERTEX_BYTES + MeshPool.FLYWHEEL_BYTES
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
        int layout = pool.vertexLayout();
        pool.flush();
        assertEquals(layout, pool.vertexLayout(), "nothing changed");
        ids.version = new Object();
        pool.flush();
        assertTrue(pool.vertexLayout() != layout, "another pack's ids");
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
