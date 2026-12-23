// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Gives a Veil program's vertex attributes the vertex elements at their locations, as OpenGL does. VulkanMod also
 * asks for equal names, and draws nothing without. It still checks the types.
 */
@Mixin(targets = "net.vulkanmod.compat.sable.veil.VeilProgramInputs", remap = false)
public abstract class ChimeraVeilAttributesMixin {
    /** The first comparison is of the names, the second of the types. */
    @ModifyExpressionValue(method = "validateFormat",
            at = @At(value = "INVOKE", target = "Ljava/lang/String;equals(Ljava/lang/Object;)Z", ordinal = 0))
    private static boolean chimera$anyName(boolean same) {
        return true;
    }
}
