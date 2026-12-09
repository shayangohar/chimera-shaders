// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The layout and mode a builder began with, which a particle sheet's swap reads. */
@Mixin(BufferBuilder.class)
public interface ChimeraBufferBuilderAccessor {
    @Accessor("format")
    VertexFormat chimera$format();

    @Accessor("mode")
    VertexFormat.Mode chimera$mode();
}
