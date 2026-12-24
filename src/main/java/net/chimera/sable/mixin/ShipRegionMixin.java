// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable.mixin;

import net.chimera.sable.ShipRegion;
import net.minecraft.core.Direction;
import net.vulkanmod.render.chunk.build.RenderRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Sable bakes no shade by direction into ships either, but only where vanilla's block renderer builds them. */
@Mixin(RenderRegion.class)
public abstract class ShipRegionMixin implements ShipRegion {
    @Unique
    private boolean chimera$ship;

    @Override
    public void chimera$onShip() {
        chimera$ship = true;
    }

    @Inject(method = "getShade", at = @At("HEAD"), cancellable = true)
    private void chimera$unshaded(Direction side, boolean shaded, CallbackInfoReturnable<Float> callback) {
        if (chimera$ship) callback.setReturnValue(1.0F);
    }
}
