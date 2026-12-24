// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.SpriteCoordinateExpander;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The builder a sprite's vertices go on to, and the sprite. */
@Mixin(SpriteCoordinateExpander.class)
public interface ChimeraSpriteExpanderAccessor {
    @Accessor("delegate")
    VertexConsumer chimera$delegate();

    @Accessor("sprite")
    TextureAtlasSprite chimera$sprite();
}
