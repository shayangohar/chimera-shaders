// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh.mixin;

import net.chimera.dh.DhMod;
import net.chimera.dh.DistantHorizons;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps Distant Horizons from turning the player's cloud option off for good; {@link CloudsMixin} hides them. */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftClientWrapper_neoforge", remap = false)
public abstract class CloudOptionMixin {
    @Inject(method = "disableVanillaClouds", at = @At("HEAD"), cancellable = true, require = 0)
    private void chimera$keepOption(CallbackInfo ci) {
        if (DhMod.running() && DistantHorizons.takeClouds()) ci.cancel();
    }
}
