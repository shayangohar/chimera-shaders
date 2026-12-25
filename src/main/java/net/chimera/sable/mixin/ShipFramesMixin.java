// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable.mixin;

import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.chimera.sable.Ships;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.vulkanmod.render.chunk.WorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ships' meshes follow the world's: taken up before a frame draws, asked for by the entities among them, and dropped
 * when VulkanMod starts over.
 */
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

    /** VulkanMod looks a ship's section up in the world's own grid, which hides entities aboard at random. */
    @Inject(method = "isSectionCompiled", at = @At("HEAD"), cancellable = true)
    private void chimera$shipSection(BlockPos pos, CallbackInfoReturnable<Boolean> callback) {
        ClientSubLevel ship = Sable.HELPER.getContainingClient(pos);
        if (ship == null) return;
        SectionPos section = SectionPos.of(pos);
        callback.setReturnValue(ship.getRenderData().isSectionCompiled(section.x(), section.y(), section.z()));
    }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void chimera$leaveShips(ClientLevel level, CallbackInfo callback) {
        Ships.leaveLevel();
    }
}
