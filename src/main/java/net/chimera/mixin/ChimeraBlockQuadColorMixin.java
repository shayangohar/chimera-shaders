// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.chimera.render.vertex.BulkQuadColor;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Marks a block model quad's bulk write, whose RGBA colour a family builder swaps back (BulkQuadColor). */
@Mixin(ModelBlockRenderer.class)
public abstract class ChimeraBlockQuadColorMixin {
    @WrapOperation(method = "putQuadData", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                    + "Lnet/minecraft/client/renderer/block/model/BakedQuad;[FFFFF[IIZ)V"))
    private void chimera$markShaded(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad,
                                    float[] brightness, float red, float green, float blue, float alpha,
                                    int[] lights, int overlay, boolean readExistingColor,
                                    Operation<Void> original) {
        BulkQuadColor.enter();
        try {
            original.call(consumer, pose, quad, brightness, red, green, blue, alpha, lights, overlay,
                    readExistingColor);
        } finally {
            BulkQuadColor.exit();
        }
    }

    @WrapOperation(method = "renderQuadList", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                    + "Lnet/minecraft/client/renderer/block/model/BakedQuad;FFFFII)V"))
    private static void chimera$markFlat(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad, float red,
                                         float green, float blue, float alpha, int light, int overlay,
                                         Operation<Void> original) {
        BulkQuadColor.enter();
        try {
            original.call(consumer, pose, quad, red, green, blue, alpha, light, overlay);
        } finally {
            BulkQuadColor.exit();
        }
    }
}
