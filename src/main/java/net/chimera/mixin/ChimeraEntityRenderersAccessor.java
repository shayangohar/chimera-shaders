// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import java.util.Map;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.EntityType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What draws each type of entity since the last resource load. */
@Mixin(EntityRenderDispatcher.class)
public interface ChimeraEntityRenderersAccessor {
    @Accessor("renderers")
    Map<EntityType<?>, EntityRenderer<?>> chimera$renderers();
}
