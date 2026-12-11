// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.flywheel.BakedBlocks;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Counts the vertices each quad adds to its buffer, for the block being tessellated. */
@Mixin(targets = "dev.engine_room.flywheel.lib.model.baked.NeoforgeMeshEmitter", remap = false)
abstract class NeoforgeMeshEmitterMixin {
    /** A baked quad's ints a vertex, as DefaultVertexFormat.BLOCK lays it out: a constant, inlined. */
    @Unique
    private static final int CHIMERA_QUAD_VERTEX_INTS = 8;

    @WrapOperation(method = "putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
            + "Lnet/minecraft/client/renderer/block/model/BakedQuad;FFFFII)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/BufferBuilder;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                    + "Lnet/minecraft/client/renderer/block/model/BakedQuad;FFFFII)V"), require = 1)
    private void chimera$quad(BufferBuilder buffer, PoseStack.Pose pose, BakedQuad quad, float red, float green,
                              float blue, float alpha, int light, int overlay, Operation<Void> original) {
        original.call(buffer, pose, quad, red, green, blue, alpha, light, overlay);
        BakedBlocks.wrote(buffer, quad.getVertices().length / CHIMERA_QUAD_VERTEX_INTS);
    }

    @WrapOperation(method = "putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
            + "Lnet/minecraft/client/renderer/block/model/BakedQuad;[FFFFF[IIZ)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/BufferBuilder;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                    + "Lnet/minecraft/client/renderer/block/model/BakedQuad;[FFFFF[IIZ)V"), require = 1)
    private void chimera$shadedQuad(BufferBuilder buffer, PoseStack.Pose pose, BakedQuad quad, float[] brightness,
                                    float red, float green, float blue, float alpha, int[] light, int overlay,
                                    boolean readAlpha, Operation<Void> original) {
        original.call(buffer, pose, quad, brightness, red, green, blue, alpha, light, overlay, readAlpha);
        BakedBlocks.wrote(buffer, quad.getVertices().length / CHIMERA_QUAD_VERTEX_INTS);
    }
}
