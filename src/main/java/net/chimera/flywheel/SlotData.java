// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import org.lwjgl.system.MemoryUtil;

/**
 * One frame slot's copy of what an engine draws with. The renderer records frames ahead of the GPU, so the data
 * the GPU reads for one frame must not change under it: each slot keeps its own buffers and catches up when its
 * turn comes round.
 */
final class SlotData {
    final Buffer uniforms;
    final Buffer instances;
    final Buffer embeddings;
    final Buffer vertices;
    final Buffer indices;
    /** The frame this slot last copied instances in. */
    private long syncedAt;
    private long meshVersion = -1;

    /** Mapped GPU memory that grows by being replaced. */
    interface Buffer {
        /** Makes room for {@code bytes}; true when the memory was replaced and holds nothing. */
        boolean ensure(long bytes);

        long address();
    }

    SlotData(Buffer uniforms, Buffer instances, Buffer embeddings, Buffer vertices, Buffer indices) {
        this.uniforms = uniforms;
        this.instances = instances;
        this.embeddings = embeddings;
        this.vertices = vertices;
        this.indices = indices;
    }

    /** Brings the slot up to the frame just prepared. No buffer is left empty, as a descriptor needs a range. */
    void sync(UniformBlock block, Instancers instancers, Embeddings embeddingData) {
        uniforms.ensure(FlwUniform.BYTES);
        MemoryUtil.memCopy(block.address(), uniforms.address(), FlwUniform.BYTES);
        syncInstances(instancers);
        embeddings.ensure(Math.max(Embeddings.MATRIX_BYTES, embeddingData.matrixBytes()));
        MemoryUtil.memCopy(embeddingData.matrices(), embeddings.address(), embeddingData.matrixBytes());
        syncMeshes(instancers.meshes);
    }

    private void syncInstances(Instancers instancers) {
        boolean all = instances.ensure(Math.max(Integer.BYTES, (long) instancers.instanceWords() * Integer.BYTES))
                || instancers.laidOutAt() > syncedAt;
        for (PackedInstancer<?> instancer : instancers.drawn()) {
            if (!all && instancer.packedAt() <= syncedAt) continue;
            MemoryUtil.memCopy(instancer.data(), instances.address() + (long) instancer.base * Integer.BYTES,
                    (long) instancer.instanceCount() * instancer.stride);
        }
        syncedAt = instancers.frame();
    }

    private void syncMeshes(MeshPool meshes) {
        // both are asked, so neither is short-circuited away
        boolean replaced = vertices.ensure(Math.max(MeshPool.VERTEX_BYTES, meshes.vertexBytes()))
                | indices.ensure(Math.max(Integer.BYTES, meshes.indexBytes()));
        if (!replaced && meshes.version() == meshVersion) return;
        MemoryUtil.memCopy(meshes.vertexData(), vertices.address(), meshes.vertexBytes());
        MemoryUtil.memCopy(meshes.indexData(), indices.address(), meshes.indexBytes());
        meshVersion = meshes.version();
    }
}
