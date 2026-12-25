// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import java.util.List;
import java.util.function.Supplier;
import net.chimera.render.WrittenMemory;

/**
 * The pool's vertices and indices as the GPU reads them: one copy for every frame slot, as the pool changes only when
 * meshes come or go. New meshes are written after the others, which frames may still be drawing; a new layout takes
 * new buffers.
 */
final class MeshBuffers<B extends WrittenMemory> {
    private final Supplier<B> buffers;
    B vertices;
    B indices;
    private int vertexLayout;
    private int indexLayout;
    /** How many of the pool's bytes the buffers hold. */
    private long vertexBytes;
    private long indexBytes;

    MeshBuffers(Supplier<B> buffers) {
        this.buffers = buffers;
    }

    /** Copies what changed in the pool since the last call. */
    void sync(MeshPool meshes) {
        if (vertices == null || meshes.vertexLayout() != vertexLayout) {
            vertices = replacement(vertices);
            vertexBytes = 0;
            vertexLayout = meshes.vertexLayout();
        }
        if (indices == null || meshes.indexLayout() != indexLayout) {
            indices = replacement(indices);
            indexBytes = 0;
            indexLayout = meshes.indexLayout();
        }
        vertexBytes = copy(vertices, vertexBytes, meshes.vertexData(), meshes.vertexBytes(), MeshPool.VERTEX_BYTES);
        indexBytes = copy(indices, indexBytes, meshes.indexData(), meshes.indexBytes(), Integer.BYTES);
    }

    private B replacement(B old) {
        if (old != null) old.free();
        return buffers.get();
    }

    /** Copies what lies past {@code held} bytes, or everything when the memory is replaced, and returns the size. */
    private static long copy(WrittenMemory to, long held, long from, long bytes, long least) {
        long start = to.ensure(Math.max(least, bytes)) ? 0 : held;
        if (bytes > start) to.put(from + start, start, bytes - start);
        return bytes;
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
