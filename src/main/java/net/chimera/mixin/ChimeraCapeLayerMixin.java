// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.render.shader.RenderedItemIds;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.CapeLayer;
import org.spongepowered.asm.mixin.Mixin;

/** A cape carries the pack's player_cape item id, as in Iris's MixinCapeLayer. */
@Mixin(CapeLayer.class)
public abstract class ChimeraCapeLayerMixin {
    @WrapMethod(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;I"
            + "Lnet/minecraft/client/player/AbstractClientPlayer;FFFFFF)V")
    private void chimera$capeId(PoseStack poses, MultiBufferSource buffers, int light, AbstractClientPlayer player,
                                float limbSwing, float limbSwingAmount, float partialTick, float age, float headYaw,
                                float headPitch, Operation<Void> original) {
        RenderedItemIds.withItem("minecraft:player_cape", () -> original.call(poses, buffers, light, player,
                limbSwing, limbSwingAmount, partialTick, age, headYaw, headPitch));
    }
}
