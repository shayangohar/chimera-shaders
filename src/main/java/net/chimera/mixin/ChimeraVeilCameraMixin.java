// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.shader.VeilCamera;
import net.vulkanmod.compat.sable.veil.VeilProgramPipelines;
import net.vulkanmod.compat.sable.veil.VeilShaderProgramAccess;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Sets Veil's camera for every draw with a Veil program, whichever way it comes. */
@Mixin(value = VeilProgramPipelines.class, remap = false)
public abstract class ChimeraVeilCameraMixin {
    @Inject(method = "prepareForDraw", at = @At("HEAD"))
    private static void chimera$fillCamera(Object shader, GraphicsPipeline pipeline,
                                           CallbackInfoReturnable<Boolean> callback) {
        if (VeilShaderProgramAccess.isWrapper(shader)) VeilCamera.fill(VeilShaderProgramAccess.programId(shader));
    }
}
