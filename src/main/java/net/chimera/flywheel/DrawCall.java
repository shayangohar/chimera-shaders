// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.material.Material;
import net.minecraft.resources.ResourceLocation;

/**
 * One draw to record: a listed draw's mesh, in a material, for some of its instancer's instances.
 *
 * @param index   where the draw's values lie in the frame slot's buffer of them
 * @param texture what the material's texture unit holds
 * @param overlay the block-breaking overlay's texture, or null outside it
 */
record DrawCall(int index, InstancedDraw draw, ProgramKey program, Material material, ResourceLocation texture,
                ResourceLocation overlay, int firstInstance, int instances) {
    /** The draw listed at {@code index} as it is: every instance, in its own material. */
    static DrawCall of(int index, InstancedDraw draw) {
        return new DrawCall(index, draw, draw.program(), draw.material, draw.material.texture(), null, 0,
                draw.instancer.packedCount());
    }
}
