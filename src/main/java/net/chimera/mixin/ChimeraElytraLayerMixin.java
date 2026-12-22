// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.render.shader.RenderedItemIds;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.ElytraLayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.PlayerModelPart;
import org.spongepowered.asm.mixin.Mixin;

/** Worn elytra carry the pack's elytra item id, or elytra_with_cape for a player showing a cape, as in Iris. */
@Mixin(ElytraLayer.class)
public abstract class ChimeraElytraLayerMixin {
    @WrapMethod(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;I"
            + "Lnet/minecraft/world/entity/LivingEntity;FFFFFF)V")
    private void chimera$elytraId(PoseStack poses, MultiBufferSource buffers, int light, LivingEntity wearer,
                                  float limbSwing, float limbSwingAmount, float partialTick, float age, float headYaw,
                                  float headPitch, Operation<Void> original) {
        boolean caped = wearer instanceof AbstractClientPlayer player && player.getSkin().capeTexture() != null
                && player.isModelPartShown(PlayerModelPart.CAPE);
        RenderedItemIds.withItem(caped ? "minecraft:elytra_with_cape" : "minecraft:elytra",
                () -> original.call(poses, buffers, light, wearer, limbSwing, limbSwingAmount, partialTick, age,
                        headYaw, headPitch));
    }
}
