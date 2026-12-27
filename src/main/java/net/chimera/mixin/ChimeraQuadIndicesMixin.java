// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.vulkanmod.vulkan.memory.AutoIndexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

/**
 * Splits a quad into corners 0 1 2 and 2 3 0, as vanilla and Sodium do; VulkanMod's second triangle is 0 2 3. Packs
 * see the order in a geometry stage, and in a flat varying, which takes the last corner's.
 */
@Mixin(value = AutoIndexBuffer.class, remap = false)
public abstract class ChimeraQuadIndicesMixin {
    @ModifyReturnValue(method = "genQuadIndices", at = @At("RETURN"), require = 1)
    private static ByteBuffer chimera$turnSecondTriangles(ByteBuffer buffer) {
        ShortBuffer indices = buffer.asShortBuffer();
        for (int quad = 0; quad < indices.limit(); quad += 6) {
            short corner = indices.get(quad);
            indices.put(quad + 3, (short) (corner + 2)).put(quad + 4, (short) (corner + 3)).put(quad + 5, corner);
        }
        return buffer;
    }

    @ModifyReturnValue(method = "genIntQuadIndices", at = @At("RETURN"), require = 1)
    private static ByteBuffer chimera$turnSecondIntTriangles(ByteBuffer buffer) {
        IntBuffer indices = buffer.asIntBuffer();
        for (int quad = 0; quad < indices.limit(); quad += 6) {
            int corner = indices.get(quad);
            indices.put(quad + 3, corner + 2).put(quad + 4, corner + 3).put(quad + 5, corner);
        }
        return buffer;
    }
}
