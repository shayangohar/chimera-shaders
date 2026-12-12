// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.BufferBuilder;
import net.chimera.flywheel.BakedBlocks;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Records each quad before the buffer multiplies its tint by the corner brightness. */
@Mixin(targets = "dev.engine_room.flywheel.lib.model.baked.NeoforgeMeshEmitter", remap = false)
abstract class NeoforgeMeshEmitterMixin {
    private static final String PUT = "putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
            + "Lnet/minecraft/client/renderer/block/model/BakedQuad;";
    private static final String BUFFER = "Ldev/engine_room/flywheel/lib/model/baked/NeoforgeMeshEmitter;getBuffer("
            + "Lnet/minecraft/client/renderer/block/model/BakedQuad;)Lcom/mojang/blaze3d/vertex/BufferBuilder;";

    @ModifyExpressionValue(method = PUT + "FFFFII)V", at = @At(value = "INVOKE", target = BUFFER))
    private BufferBuilder chimera$quad(BufferBuilder buffer, @Local(argsOnly = true) BakedQuad quad,
                                       @Local(argsOnly = true, ordinal = 0) float red,
                                       @Local(argsOnly = true, ordinal = 1) float green,
                                       @Local(argsOnly = true, ordinal = 2) float blue) {
        if (buffer != null) BakedBlocks.wrote(buffer, quad.getVertices(), null, red, green, blue, false);
        return buffer;
    }

    @ModifyExpressionValue(method = PUT + "[FFFFF[IIZ)V", at = @At(value = "INVOKE", target = BUFFER))
    private BufferBuilder chimera$shadedQuad(BufferBuilder buffer, @Local(argsOnly = true) BakedQuad quad,
                                             @Local(argsOnly = true) float[] brightness,
                                             @Local(argsOnly = true, ordinal = 0) float red,
                                             @Local(argsOnly = true, ordinal = 1) float green,
                                             @Local(argsOnly = true, ordinal = 2) float blue,
                                             @Local(argsOnly = true) boolean readColour) {
        if (buffer != null) BakedBlocks.wrote(buffer, quad.getVertices(), brightness, red, green, blue, readColour);
        return buffer;
    }
}
