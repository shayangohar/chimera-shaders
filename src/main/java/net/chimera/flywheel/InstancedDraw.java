// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's InstancedDraw, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.material.Material;
import java.util.Comparator;
import org.lwjgl.system.MemoryUtil;

/** One mesh of an instancer's model: a single draw call covers all the instances. */
final class InstancedDraw {
    /** Lower bias first, then the model's own mesh order, then like materials together. */
    static final Comparator<InstancedDraw> ORDER = Comparator
            .comparingInt((InstancedDraw draw) -> draw.instancer.key.bias())
            .thenComparingInt(draw -> draw.meshIndex)
            .thenComparing(draw -> draw.material, MaterialBits.ORDER);

    final PackedInstancer<?> instancer;
    final MeshPool.Entry mesh;
    final Material material;
    final int meshIndex;
    private final ProgramKey program;
    private boolean deleted;

    InstancedDraw(PackedInstancer<?> instancer, MeshPool.Entry mesh, Material material, int meshIndex) {
        this.instancer = instancer;
        this.mesh = mesh;
        this.material = material;
        this.meshIndex = meshIndex;
        this.program = ProgramKey.of(instancer.key.type(), material, instancer.key.embedding() == null
                ? ProgramKey.Context.LEVEL : ProgramKey.Context.EMBEDDED);
    }

    boolean deleted() {
        return deleted;
    }

    /** The program that draws this, which differs inside an embedding. */
    ProgramKey program() {
        return program;
    }

    static final int UNIFORM_BYTES = 4 * Integer.BYTES;

    /** Writes the four ints the shaders read as {@code _chimera_draw}. */
    void writeUniform(long address) {
        writeUniform(address, material);
    }

    /** The same with another material's properties, as the breaking overlay draws the mesh. */
    void writeUniform(long address, Material as) {
        Embedding embedding = instancer.key.embedding();
        MemoryUtil.memPutInt(address, MaterialBits.pack(as));
        MemoryUtil.memPutInt(address + 4, mesh.baseVertex());
        MemoryUtil.memPutInt(address + 8, instancer.base);
        MemoryUtil.memPutInt(address + 12, embedding == null ? 0 : embedding.matrixIndex);
    }

    void delete(MeshPool meshes) {
        deleted = true;
        meshes.release(mesh);
    }
}
