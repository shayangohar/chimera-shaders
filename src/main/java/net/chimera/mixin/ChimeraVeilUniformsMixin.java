// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.shader.VeilCamera;
import net.chimera.render.shader.VeilSamplers;
import net.vulkanmod.compat.sable.veil.VeilProgramPipelines;
import net.vulkanmod.compat.sable.veil.VeilShaderProgramAccess;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Sets what Chimera added to a Veil program, for every draw with it. */
@Mixin(value = VeilProgramPipelines.class, remap = false)
public abstract class ChimeraVeilUniformsMixin {
    @Inject(method = "prepareForDraw", at = @At("HEAD"))
    private static void chimera$fill(Object shader, GraphicsPipeline pipeline,
                                     CallbackInfoReturnable<Boolean> callback) {
        if (!VeilShaderProgramAccess.isWrapper(shader)) return;
        int program = VeilShaderProgramAccess.programId(shader);
        VeilCamera.fill(program);
        VeilSamplers.fill(program);
    }
}
