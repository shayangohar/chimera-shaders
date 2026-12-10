// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's InstancedDraw, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.material.Material;
import java.util.Comparator;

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
    private boolean deleted;

    InstancedDraw(PackedInstancer<?> instancer, MeshPool.Entry mesh, Material material, int meshIndex) {
        this.instancer = instancer;
        this.mesh = mesh;
        this.material = material;
        this.meshIndex = meshIndex;
    }

    boolean deleted() {
        return deleted;
    }

    void delete(MeshPool meshes) {
        if (deleted) return;
        deleted = true;
        meshes.release(mesh);
    }
}
