// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable.mixin;

import net.vulkanmod.render.chunk.RenderSection;
import net.vulkanmod.render.chunk.build.task.ChunkTask;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = ChunkTask.class, remap = false)
public interface ShipTaskAccessor {
    @Accessor("section")
    RenderSection chimera$section();
}
