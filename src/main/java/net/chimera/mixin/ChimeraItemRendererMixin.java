// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.render.shader.RenderedItemIds;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;

/**
 * As Iris's MixinItemRenderer: while an item renders, its id is the current rendered item id, and a block
 * item's blockEntityId is 1.
 */
@Mixin(ItemRenderer.class)
public abstract class ChimeraItemRendererMixin {
    @WrapMethod(method = "render")
    private void chimera$itemId(ItemStack stack, ItemDisplayContext context, boolean leftHand, PoseStack poses,
                                MultiBufferSource buffers, int light, int overlay, BakedModel model,
                                Operation<Void> original) {
        RenderedItemIds.withItem(stack,
                () -> original.call(stack, context, leftHand, poses, buffers, light, overlay, model));
    }
}
