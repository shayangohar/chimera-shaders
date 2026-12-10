// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.material.Material;

/**
 * One draw to record: a listed draw's mesh, in a material, for some of its instancer's instances.
 *
 * @param index    where the draw's values lie in the frame slot's buffer of them
 * @param breaking the stage of the block-breaking overlay this draws, from 0, or {@link #WHOLE} outside it
 */
record DrawCall(int index, InstancedDraw draw, ProgramKey program, Material material, int firstInstance,
                int instances, int breaking) {
    static final int WHOLE = -1;

    /** The draw listed at {@code index} as it is: every instance, in its own material. */
    static DrawCall of(int index, InstancedDraw draw) {
        return new DrawCall(index, draw, draw.program(), draw.material, 0, draw.instancer.packedCount(), WHOLE);
    }
}
