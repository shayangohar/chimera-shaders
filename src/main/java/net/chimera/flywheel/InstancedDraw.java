// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's InstancedDraw, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.material.Material;
import java.util.Comparator;
import net.chimera.flywheel.vanilla.GameModelMaterial;
import net.chimera.render.shader.RenderedItemIds;
import net.minecraft.world.item.Item;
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
        this.program = ProgramKey.of(instancer.key.type(), material,
                ProgramKey.Context.of(instancer.key.embedding() != null, false));
    }

    /** Whether it casts as an entity. A structure's parts do; a game model does when an entity owns it. */
    boolean entity() {
        return gameModel() ? instancer.key.visual().entity() : instancer.key.entity();
    }

    boolean gameModel() {
        return PackLanes.gameModel(material);
    }

    boolean deleted() {
        return deleted;
    }

    /** The program that draws this, which differs inside an embedding. */
    ProgramKey program() {
        return program;
    }

    static final int UNIFORM_BYTES = 12 * Integer.BYTES;

    /**
     * Writes the draw values, EntityIds.xy, where last frame's poses start and how many there are, whether the
     * instances come through the cull list, EntityIds.z, and the ids a Colorwheel program reads, with the overlay's
     * material when the block is breaking.
     */
    void writeUniform(long address, Material as, boolean listed) {
        Embedding embedding = instancer.key.embedding();
        MemoryUtil.memPutInt(address, MaterialBits.pack(as));
        MemoryUtil.memPutInt(address + 4, mesh.baseVertex());
        MemoryUtil.memPutInt(address + 8, instancer.base);
        MemoryUtil.memPutInt(address + 12, embedding == null ? 0 : embedding.matrixIndex);
        VisualOwner visual = instancer.key.visual();
        Item item = material instanceof GameModelMaterial game ? game.item() : null;
        MemoryUtil.memPutInt(address + 16, visual.entity() ? visual.id() : 0);
        MemoryUtil.memPutInt(address + 20, RenderedItemIds.blockEntityId(item, visual.entity() ? 0 : visual.id()));
        MemoryUtil.memPutInt(address + 24, instancer.previousBase);
        MemoryUtil.memPutInt(address + 28, instancer.previousCount);
        MemoryUtil.memPutInt(address + 32, listed ? 1 : 0);
        MemoryUtil.memPutInt(address + 36, RenderedItemIds.idOf(item) & 0xFFFF);
        MemoryUtil.memPutInt(address + 40, visual.entityId());
        MemoryUtil.memPutInt(address + 44, visual.blockEntityId());
    }

    void delete(MeshPool meshes) {
        deleted = true;
        meshes.release(mesh);
    }
}
