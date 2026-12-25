// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import net.minecraft.world.item.Item;

/**
 * The material of a model the game's own renderer would draw, so without ambient occlusion. A pack gives it that
 * renderer's program, even on the block atlas, where Create's parts take the terrain's.
 */
public final class GameModelMaterial extends SimpleMaterial {
    /** The program a pack draws the game's own model with. */
    public enum Program {
        BLOCK_ENTITY, ENTITY,
        /** For an entity's model the game blends, though no pixel of it needs that. */
        ENTITY_TRANSLUCENT
    }

    private final Program program;
    private final Item item;

    public GameModelMaterial(Builder builder) {
        this(builder, Program.BLOCK_ENTITY, null);
    }

    /** @param item what the model is of, whose id packs read; null for anything but an item */
    public GameModelMaterial(Builder builder, Program program, Item item) {
        super(builder.ambientOcclusion(false));
        this.program = program;
        this.item = item;
    }

    public Program program() {
        return program;
    }

    public Item item() {
        return item;
    }
}
