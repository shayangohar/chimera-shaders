// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.render.shader.RenderedItemIds;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.HorseArmorLayer;
import net.minecraft.world.entity.animal.horse.Horse;
import org.spongepowered.asm.mixin.Mixin;

/** Horse armour carries its item.properties id, as in Iris's MixinHorseArmorLayer. */
@Mixin(HorseArmorLayer.class)
public abstract class ChimeraHorseArmorLayerMixin {
    @WrapMethod(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;I"
            + "Lnet/minecraft/world/entity/animal/horse/Horse;FFFFFF)V")
    private void chimera$armorId(PoseStack poses, MultiBufferSource buffers, int light, Horse horse, float limbSwing,
                                 float limbSwingAmount, float partialTick, float age, float headYaw, float headPitch,
                                 Operation<Void> original) {
        RenderedItemIds.withItem(horse.getBodyArmorItem().getItem(), () -> original.call(poses, buffers, light, horse,
                limbSwing, limbSwingAmount, partialTick, age, headYaw, headPitch));
    }
}
