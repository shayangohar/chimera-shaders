// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.shader.BareDraws;
import net.vulkanmod.compat.sable.veil.VeilShaderProgramAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lets VulkanMod find a Veil program's pipeline by the program in use, without the shader object it asks for. */
@Mixin(value = VeilShaderProgramAccess.class, remap = false)
public abstract class ChimeraVeilOwnerMixin {
    @Inject(method = "isWrapper", at = @At("HEAD"), cancellable = true)
    private static void chimera$isInUse(Object shader, CallbackInfoReturnable<Boolean> cir) {
        if (shader instanceof BareDraws.InUse) cir.setReturnValue(true);
    }

    @Inject(method = "programId", at = @At("HEAD"), cancellable = true)
    private static void chimera$programInUse(Object shader, CallbackInfoReturnable<Integer> cir) {
        if (shader instanceof BareDraws.InUse inUse) cir.setReturnValue(inUse.program());
    }
}
