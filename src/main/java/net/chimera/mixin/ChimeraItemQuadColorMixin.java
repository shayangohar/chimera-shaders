// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.chimera.render.vertex.BulkQuadColor;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Marks an item quad's bulk write, whose RGBA colour a family builder swaps back (BulkQuadColor). */
@Mixin(ItemRenderer.class)
public abstract class ChimeraItemQuadColorMixin {
    @WrapOperation(method = "renderQuadList", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                    + "Lnet/minecraft/client/renderer/block/model/BakedQuad;FFFFIIZ)V"))
    private void chimera$markBulk(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad, float red,
                                  float green, float blue, float alpha, int light, int overlay,
                                  boolean readExistingColor, Operation<Void> original) {
        BulkQuadColor.enter();
        try {
            original.call(consumer, pose, quad, red, green, blue, alpha, light, overlay, readExistingColor);
        } finally {
            BulkQuadColor.exit();
        }
    }
}
