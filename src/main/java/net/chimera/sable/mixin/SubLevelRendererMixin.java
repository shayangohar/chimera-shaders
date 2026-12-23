// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable.mixin;

import dev.ryanhcode.sable.sublevel.render.SubLevelRenderer;
import dev.ryanhcode.sable.sublevel.render.dispatcher.SubLevelRenderDispatcher;
import net.chimera.sable.Ships;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Hands Sable Chimera's ship renderer while a pack draws. */
@Mixin(value = SubLevelRenderer.class, remap = false)
public abstract class SubLevelRendererMixin {
    @Inject(method = "getDispatcher", at = @At("HEAD"), cancellable = true)
    private static void chimera$dispatcher(CallbackInfoReturnable<SubLevelRenderDispatcher> callback) {
        SubLevelRenderDispatcher ours = Ships.dispatcher();
        if (ours != null) callback.setReturnValue(ours);
    }
}
