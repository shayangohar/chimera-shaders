// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.vulkanmod.render.vertex.TerrainBufferBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Sorts a translucent section's quads into 16-bit indices as long as its vertices fit them. VulkanMod goes by the
 * indices instead, so past 10,922 quads it writes 32-bit ones, which it still binds and draws as 16-bit.
 */
@Mixin(value = TerrainBufferBuilder.class, remap = false)
public abstract class ChimeraSortedIndicesMixin {
    @Shadow private int vertexCount;

    @ModifyArg(method = "storeRenderedBuffer", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/VertexFormat$IndexType;least(I)"
                    + "Lcom/mojang/blaze3d/vertex/VertexFormat$IndexType;"), require = 1)
    private int chimera$leastForVertices(int indices) {
        return vertexCount;
    }
}
