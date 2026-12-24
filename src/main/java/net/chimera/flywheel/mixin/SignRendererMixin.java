// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.flywheel.vanilla.SignVisual;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.SignRenderer;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.properties.WoodType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Leaves the board of a sign, hanging ones too, to its instance once a visual draws it (SignVisual). */
@Mixin(SignRenderer.class)
abstract class SignRendererMixin {
    @WrapWithCondition(method = "renderSignWithText", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/blockentity/SignRenderer;renderSign("
                    + "Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;"
                    + "IILnet/minecraft/world/level/block/state/properties/WoodType;"
                    + "Lnet/minecraft/client/model/Model;)V"))
    private boolean chimera$leaveBoardToInstance(SignRenderer renderer, PoseStack poses, MultiBufferSource buffers,
                                                 int light, int overlay, WoodType wood, Model model,
                                                 @Local(argsOnly = true) SignBlockEntity sign) {
        return !SignVisual.draws(sign);
    }
}
