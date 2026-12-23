// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable.mixin;

import net.chimera.sable.Ships;
import net.minecraft.client.multiplayer.ClientLevel;
import net.vulkanmod.render.chunk.WorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Ships' meshes follow the world's: taken up before a frame draws, and dropped when VulkanMod starts over. */
@Mixin(value = WorldRenderer.class, remap = false)
public abstract class ShipFramesMixin {
    @Inject(method = "uploadSections", at = @At("RETURN"))
    private void chimera$ships(CallbackInfoReturnable<Boolean> callback) {
        Ships.beginFrame();
    }

    @Inject(method = "allChanged", at = @At("RETURN"))
    private void chimera$dropShipMeshes(CallbackInfo callback) {
        Ships.reset();
    }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void chimera$leaveShips(ClientLevel level, CallbackInfo callback) {
        Ships.leaveLevel();
    }
}
