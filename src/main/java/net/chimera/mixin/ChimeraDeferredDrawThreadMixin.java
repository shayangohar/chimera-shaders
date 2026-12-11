// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import net.vulkanmod.compat.render.GuiEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * While a screen is open, VulkanMod readies a GUI entity draw each time a model part compiles. Flywheel compiles
 * model parts for its visuals on worker threads, where render state may not be touched ("Rendersystem called from
 * wrong thread", from Vanillin's chests); there the part compiles as vanilla's does.
 */
@Mixin(value = GuiEntityRenderState.class, remap = false)
public abstract class ChimeraDeferredDrawThreadMixin {
    @Inject(method = "prepareDeferredDraw", at = @At("HEAD"), cancellable = true, require = 1)
    private static void chimera$renderThreadOnly(CallbackInfo ci) {
        if (!RenderSystem.isOnRenderThread()) ci.cancel();
    }
}
