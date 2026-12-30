// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Ends the text of a shader include with a zero. Reforged leaves it out, but its release callback measures the
 * text by looking for one, so it read past the buffer and now and then crashed the game.
 */
@Mixin(targets = "net.vulkanmod.vulkan.shader.SPIRVUtils$ShaderIncluder", remap = false)
public abstract class ChimeraIncludeTextMixin {
    @WrapOperation(method = "createIncludeResult", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/system/MemoryUtil;memAlloc(I)Ljava/nio/ByteBuffer;"), require = 1)
    private static ByteBuffer chimera$endWithZero(int size, Operation<ByteBuffer> original) {
        // past the limit the caller's flip sets, so the length shaderc is given stays the same
        return original.call(size + 1).put(size, (byte) 0);
    }
}
