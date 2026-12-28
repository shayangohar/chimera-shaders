// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stops the copy of the light map that Distant Horizons uploads each frame, which the frame would wait for. Only its
 * own OpenGL engine reads the copy; everything else just wants the wrapper to exist.
 */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.misc.LightMapWrapper_neoforge", remap = false)
public abstract class LightMapCopyMixin {
    @Inject(method = "uploadLightmap", at = @At("HEAD"), cancellable = true, require = 0)
    private void chimera$skipUpload(NativeImage image, CallbackInfo ci) {
        ci.cancel();
    }
}
