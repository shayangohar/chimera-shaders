// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.lib.material.SimpleMaterial;

/**
 * The material of a model the game's own renderer would draw, so without ambient occlusion. A pack gives it that
 * renderer's program, even on the block atlas, where Create's parts take the terrain's.
 */
public final class GameModelMaterial extends SimpleMaterial {
    public GameModelMaterial(Builder builder) {
        super(builder.ambientOcclusion(false));
    }
}
