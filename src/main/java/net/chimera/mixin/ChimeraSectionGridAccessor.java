// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.vulkanmod.render.chunk.SectionGrid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = SectionGrid.class, remap = false)
public interface ChimeraSectionGridAccessor {
    /** The sections along x and along z. */
    @Accessor("gridWidth")
    int chimera$width();
}
