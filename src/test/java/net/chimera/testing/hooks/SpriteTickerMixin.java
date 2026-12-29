// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing.hooks;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Skips a sprite's tick, as a mod that animates only what is seen does. */
@Mixin(targets = "net.minecraft.client.renderer.texture.SpriteContents$Ticker")
abstract class SpriteTickerMixin {
    @Inject(method = "tickAndUpload", at = @At("HEAD"), cancellable = true)
    private void test$skip(int x, int y, CallbackInfo info) {
        if (x < 0) info.cancel();
    }
}
