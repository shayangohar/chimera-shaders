// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.chimera.render.shader.VeilPrograms;
import net.vulkanmod.gl.GlProgram;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter;
import org.spongepowered.asm.mixin.Mixin;

/** Converts Veil programs that OpenGL takes and VulkanMod's converter refuses or gets wrong. */
@Mixin(value = LevititeShaderConverter.class, remap = false)
public abstract class ChimeraVeilConverterMixin {
    @WrapMethod(method = "convert")
    private static LevititeShaderConverter.Result chimera$convert(GlProgram.LinkedProgram program,
            Operation<LevititeShaderConverter.Result> original) {
        return VeilPrograms.convert(program, ready -> original.call(ready));
    }
}
