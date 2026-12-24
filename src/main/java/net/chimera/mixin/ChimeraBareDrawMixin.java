// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.shader.BareDraws;
import net.vulkanmod.compat.opengl.GlDrawContract;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Draws what VulkanMod would drop for having no vertex attributes. */
@Mixin(value = GlDrawContract.class, remap = false)
public abstract class ChimeraBareDrawMixin {
    /** Once VulkanMod has found nothing to draw, as the program in use may be left over from an earlier draw. */
    @Inject(method = "drawArrays", at = @At(value = "INVOKE",
            target = "Lnet/vulkanmod/compat/opengl/GlDrawOptions;shouldPreserveLegacyBridge()Z"), cancellable = true)
    private static void chimera$drawBare(int mode, int first, int count, CallbackInfo ci) {
        if (BareDraws.draw(mode, first, count)) ci.cancel();
    }
}
