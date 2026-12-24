// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import java.util.Map;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What draws each type of block entity since the last resource load. */
@Mixin(BlockEntityRenderDispatcher.class)
public interface ChimeraBlockEntityRenderersAccessor {
    @Accessor("renderers")
    Map<BlockEntityType<?>, BlockEntityRenderer<?>> chimera$renderers();
}
