// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import foundry.veil.ext.RenderTargetExtension;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Veil binds Minecraft's main target by its framebuffer's number, but VulkanMod shows only framebuffer 0. What Veil's
 * post pipelines made for the screen, such as Aeronautics' hot air, went to one nobody sees.
 */
@Pseudo
@Mixin(targets = {"foundry.veil.impl.client.render.framebuffer.DSAAdvancedFboImpl",
        "foundry.veil.impl.client.render.framebuffer.LegacyAdvancedFboImpl",
        "foundry.veil.impl.client.render.wrapper.VanillaAdvancedFboWrapper",
        "foundry.veil.impl.client.render.wrapper.DSAVanillaAdvancedFboWrapper",
        "foundry.veil.impl.client.render.wrapper.LegacyVanillaAdvancedFboWrapper"}, remap = false)
public abstract class ChimeraVeilMainTargetMixin {
    @WrapOperation(method = {"resolveToRenderTarget", "bindDraw", "getId"}, at = @At(value = "FIELD",
            target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;frameBufferId:I"), require = 0)
    private int chimera$shownFramebuffer(RenderTarget target, Operation<Integer> original) {
        // Veil may have pointed it at a framebuffer of its own
        boolean redirected = ((RenderTargetExtension) target).veil$getTexture(0) != 0;
        return target instanceof MainTarget && !redirected ? 0 : original.call(target);
    }
}
