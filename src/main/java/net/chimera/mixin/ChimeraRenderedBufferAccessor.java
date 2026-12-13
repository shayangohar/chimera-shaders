// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.vulkanmod.render.vertex.TerrainBufferBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The worker copies this mesh before releasing the builder's rendered buffer. */
@Mixin(value = TerrainBufferBuilder.RenderedBuffer.class, remap = false)
public interface ChimeraRenderedBufferAccessor {
    @Accessor("this$0")
    TerrainBufferBuilder chimera$builder();
}
