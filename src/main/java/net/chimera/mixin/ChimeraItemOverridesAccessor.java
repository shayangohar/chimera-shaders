// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What a model's overrides ask of a stack to pick among themselves. */
@Mixin(ItemOverrides.class)
public interface ChimeraItemOverridesAccessor {
    @Accessor("properties")
    ResourceLocation[] chimera$properties();
}
