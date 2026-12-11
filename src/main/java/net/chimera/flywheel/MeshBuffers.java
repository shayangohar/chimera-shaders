// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import java.util.List;
import java.util.function.Supplier;
import org.lwjgl.system.MemoryUtil;

/**
 * The pool's vertices and indices as the GPU reads them: one copy for every frame slot, as the pool changes only when
 * meshes come or go. A change takes new buffers, so frames still drawing with the old ones are left alone.
 */
final class MeshBuffers<B extends SlotData.Buffer> {
    private final Supplier<B> buffers;
    B vertices;
    B indices;
    private long version = -1;

    MeshBuffers(Supplier<B> buffers) {
        this.buffers = buffers;
    }

    /** Copies the pool if it changed since the last call. */
    void sync(MeshPool meshes) {
        if (vertices != null && meshes.version() == version) return;
        B nextVertices = buffers.get();
        B nextIndices = buffers.get();
        copy(nextVertices, meshes.vertexData(), meshes.vertexBytes(), MeshPool.VERTEX_BYTES);
        copy(nextIndices, meshes.indexData(), meshes.indexBytes(), Integer.BYTES);
        free();
        vertices = nextVertices;
        indices = nextIndices;
        version = meshes.version();
    }

    private static void copy(SlotData.Buffer to, long from, long bytes, long least) {
        to.ensure(Math.max(least, bytes));
        MemoryUtil.memCopy(from, to.address(), bytes);
        to.wrote(0, bytes);
    }

    List<B> buffers() {
        return vertices == null ? List.of() : List.of(vertices, indices);
    }

    void free() {
        if (vertices == null) return;
        vertices.free();
        indices.free();
        vertices = null;
        indices = null;
    }
}
