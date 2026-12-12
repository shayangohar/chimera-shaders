// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.BufferBuilder;
import net.chimera.flywheel.BakedBlocks;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Counts the vertices each quad adds to its buffer, for the block being tessellated. */
@Mixin(targets = "dev.engine_room.flywheel.lib.model.baked.NeoforgeMeshEmitter", remap = false)
abstract class NeoforgeMeshEmitterMixin {
    // both putBulkData overloads pick the quad's buffer first; a name alone would select only one of them
    @ModifyExpressionValue(method = {
            "putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                    + "Lnet/minecraft/client/renderer/block/model/BakedQuad;FFFFII)V",
            "putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                    + "Lnet/minecraft/client/renderer/block/model/BakedQuad;[FFFFF[IIZ)V"}, at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/lib/model/baked/NeoforgeMeshEmitter;getBuffer("
                    + "Lnet/minecraft/client/renderer/block/model/BakedQuad;)"
                    + "Lcom/mojang/blaze3d/vertex/BufferBuilder;"))
    private BufferBuilder chimera$quad(BufferBuilder buffer, @Local(argsOnly = true) BakedQuad quad) {
        if (buffer != null) BakedBlocks.wrote(buffer, quad.getVertices().length / IQuadTransformer.STRIDE);
        return buffer;
    }
}
