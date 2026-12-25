// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.entity.PaintingRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.entity.decoration.Painting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Draws a painting's own shape, without the rest an entity brings. */
@Mixin(PaintingRenderer.class)
public interface ChimeraPaintingRendererInvoker {
    @Invoker("renderPainting")
    void chimera$renderPainting(PoseStack poses, VertexConsumer into, Painting painting, int width, int height,
                                TextureAtlasSprite front, TextureAtlasSprite back);
}
