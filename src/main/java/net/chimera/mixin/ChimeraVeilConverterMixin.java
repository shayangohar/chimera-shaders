// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.shader.VeilPrograms;
import net.vulkanmod.gl.GlProgram;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Lets a Veil program convert whose vertex stage writes more than its fragment stage reads, as OpenGL does. */
@Mixin(value = LevititeShaderConverter.class, remap = false)
public abstract class ChimeraVeilConverterMixin {
    @ModifyVariable(method = "convert", at = @At("HEAD"), argsOnly = true)
    private static GlProgram.LinkedProgram chimera$dropUnreadOutputs(GlProgram.LinkedProgram program) {
        return VeilPrograms.withoutUnreadOutputs(program);
    }
}
