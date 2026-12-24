// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.List;
import net.chimera.render.vertex.ModelShape;
import net.minecraft.client.color.item.ItemColors;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** Hands an item's faces over whole where the builder takes them (ModelShape), such as those on Create's belts. */
@Mixin(ItemRenderer.class)
public abstract class ChimeraItemQuadsMixin {
    @Shadow @Final private ItemColors itemColors;

    @WrapMethod(method = "renderQuadList")
    private void chimera$wholeFaces(PoseStack poses, VertexConsumer into, List<BakedQuad> quads, ItemStack stack,
                                    int light, int overlay, Operation<Void> original) {
        if (!ModelShape.ON || !(into instanceof ModelShape.Sink sink)
                || !sink.chimera$shapes(quads, chimera$tints(quads, stack), poses.last(), null, light, overlay)) {
            original.call(poses, into, quads, stack, light, overlay);
        }
    }

    @Unique
    private int[] chimera$tints(List<BakedQuad> quads, ItemStack stack) {
        int[] tints = new int[quads.size()];
        for (int i = 0; i < tints.length; i++) {
            BakedQuad quad = quads.get(i);
            tints[i] = quad.isTinted() && !stack.isEmpty() ? itemColors.getColor(stack, quad.getTintIndex()) : -1;
        }
        return tints;
    }
}
