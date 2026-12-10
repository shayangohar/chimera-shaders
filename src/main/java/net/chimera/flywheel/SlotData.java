// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import java.util.List;
import java.util.function.Supplier;
import org.lwjgl.system.MemoryUtil;

/**
 * One frame slot's copy of what an engine draws with. The renderer records frames ahead of the GPU, so the data
 * the GPU reads for one frame must not change under it: each slot keeps its own buffers and catches up when its
 * turn comes round.
 */
final class SlotData<B extends SlotData.Buffer> {
    final B uniforms;
    final B instances;
    final B embeddings;
    final B vertices;
    final B indices;
    /** Each draw's values, {@link #DRAW_STEP} apart in the order the draws are listed. */
    final B draws;
    final B lightTable;
    final B lightData;
    /** The distance between two draws' values: a multiple of every device's uniform buffer offset alignment. */
    static final int DRAW_STEP = 256;
    /** Room after the listed draws' values for those of the breaking overlay's draws. */
    static final int EXTRA_DRAWS = 32;
    /** The frame this slot last copied instances in. */
    private long syncedAt;
    private long meshVersion = -1;
    private long lightVersion = -1;

    /** Mapped GPU memory that grows by being replaced. */
    interface Buffer {
        /** Makes room for {@code bytes}; true when the memory was replaced and holds nothing. */
        boolean ensure(long bytes);

        long address();
    }

    /** {@code buffers} makes each of the slot's buffers. */
    SlotData(Supplier<B> buffers) {
        this.uniforms = buffers.get();
        this.instances = buffers.get();
        this.embeddings = buffers.get();
        this.vertices = buffers.get();
        this.indices = buffers.get();
        this.draws = buffers.get();
        this.lightTable = buffers.get();
        this.lightData = buffers.get();
    }

    List<B> buffers() {
        return List.of(uniforms, instances, embeddings, vertices, indices, draws, lightTable, lightData);
    }

    /** Brings the slot up to the frame just prepared. No buffer is left empty, as a descriptor needs a range. */
    void sync(UniformBlock block, Instancers instancers, Embeddings embeddingData, LightSections light) {
        uniforms.ensure(FlwUniform.BYTES);
        MemoryUtil.memCopy(block.address(), uniforms.address(), FlwUniform.BYTES);
        syncInstances(instancers);
        embeddings.ensure(Math.max(Embeddings.MATRIX_BYTES, embeddingData.matrixBytes()));
        MemoryUtil.memCopy(embeddingData.matrices(), embeddings.address(), embeddingData.matrixBytes());
        syncMeshes(instancers.meshes);
        List<InstancedDraw> listed = instancers.draws();
        draws.ensure((long) (listed.size() + EXTRA_DRAWS) * DRAW_STEP);
        for (int i = 0; i < listed.size(); i++) {
            listed.get(i).writeUniform(drawAddress(i));
        }
        syncLight(light);
    }

    /** Where the values of the draw at {@code index} lie. */
    long drawAddress(int index) {
        return draws.address() + (long) index * DRAW_STEP;
    }

    private void syncLight(LightSections light) {
        int[] table = light.table();
        boolean replaced = lightTable.ensure((long) table.length * Integer.BYTES)
                | lightData.ensure(Math.max(Integer.BYTES, light.dataBytes()));
        if (!replaced && light.version() == lightVersion) return;
        for (int i = 0; i < table.length; i++) {
            MemoryUtil.memPutInt(lightTable.address() + (long) i * Integer.BYTES, table[i]);
        }
        MemoryUtil.memCopy(light.data(), lightData.address(), light.dataBytes());
        lightVersion = light.version();
    }

    private void syncInstances(Instancers instancers) {
        boolean all = instances.ensure(Math.max(Integer.BYTES, (long) instancers.instanceWords() * Integer.BYTES))
                || instancers.laidOutAt() > syncedAt;
        for (PackedInstancer<?> instancer : instancers.drawn()) {
            if (!all && instancer.packedAt() <= syncedAt) continue;
            MemoryUtil.memCopy(instancer.data(), instances.address() + (long) instancer.base * Integer.BYTES,
                    (long) instancer.packedCount() * instancer.stride);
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
