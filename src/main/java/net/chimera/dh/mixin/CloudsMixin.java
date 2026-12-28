// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.chimera.dh.DhMod;
import net.chimera.dh.DistantHorizons;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Leaves the game's clouds out while Distant Horizons draws its own; the player's option stays as it is. */
@Mixin(Options.class)
public abstract class CloudsMixin {
    @ModifyReturnValue(method = "getCloudsType", at = @At("RETURN"))
    private CloudStatus chimera$hideClouds(CloudStatus clouds) {
        return DhMod.running() && DistantHorizons.hidesClouds() ? CloudStatus.OFF : clouds;
    }
}
