// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import net.chimera.dh.DhMod;
import net.chimera.dh.DistantHorizons;
import net.minecraft.client.renderer.RenderType;
import net.vulkanmod.render.chunk.WorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Draws the game's water once, as vanilla does, while Distant Horizons' lies beyond it. VulkanMod draws the underside
 * of its surface over it, which hides more of what is below and would end in a sharp line at the LODs.
 */
@Mixin(value = WorldRenderer.class, remap = false)
public abstract class WaterCullMixin {
    @WrapWithCondition(method = "renderSectionLayer", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;disableCull()V"))
    private boolean chimera$cullWater(@Local(argsOnly = true) RenderType renderType) {
        return renderType != RenderType.translucent() || !DhMod.running() || !DistantHorizons.matchesWater();
    }
}
