// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.Arrays;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Iris's separateAo in block quads written outside chunk meshes: falling blocks, moving pistons, and what Create and
 * Flywheel bake. Their AO and shade brightness is dropped, not moved to alpha, as Iris drops it.
 */
@Mixin(BufferBuilder.class)
public abstract class ChimeraBufferBuilderSeparateAoMixin implements VertexConsumer {
    @Override
    public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float[] brightness, float red, float green,
                            float blue, float alpha, int[] lights, int overlay, boolean readExistingColor) {
        float[] shade = brightness;
        if (ChimeraTerrainPipelines.separateAoActive()) {
            // a new array, as the caller may reuse its own
            shade = new float[brightness.length];
            Arrays.fill(shade, 1.0F);
        }
        VertexConsumer.super.putBulkData(pose, quad, shade, red, green, blue, alpha, lights, overlay,
                readExistingColor);
    }
}
