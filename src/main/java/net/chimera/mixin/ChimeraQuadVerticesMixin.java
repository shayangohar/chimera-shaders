// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.vulkanmod.render.model.quad.BakedQuadDeduplicator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Gives every quad its own vertices again. VulkanMod files each new array in a map by its contents; Create then edits
 * its connected-texture copies, so each leaves a stale entry that every later copy of the face is compared with.
 */
@Mixin(value = BakedQuadDeduplicator.class, remap = false)
public abstract class ChimeraQuadVerticesMixin {
    @Inject(method = "deduplicateVertices", at = @At("HEAD"), cancellable = true)
    private static void chimera$keepOwnVertices(int[] vertices, CallbackInfoReturnable<int[]> result) {
        result.setReturnValue(vertices);
    }
}
