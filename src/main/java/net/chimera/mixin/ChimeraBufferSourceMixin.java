// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.shader.PackBatches;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Draws what a mod batches in a buffer source of its own with the pack's programs (PackBatches). */
@Mixin(MultiBufferSource.BufferSource.class)
public abstract class ChimeraBufferSourceMixin {
    @WrapOperation(method = "getBuffer", at = @At(value = "NEW",
            target = "Lcom/mojang/blaze3d/vertex/BufferBuilder;"), require = 2)
    private BufferBuilder chimera$widen(ByteBufferBuilder buffer, VertexFormat.Mode mode, VertexFormat format,
                                        Operation<BufferBuilder> original, @Local(argsOnly = true) RenderType type) {
        return original.call(buffer, mode, PackBatches.format((MultiBufferSource.BufferSource) (Object) this, type));
    }

    @WrapOperation(method = "endBatch(Lnet/minecraft/client/renderer/RenderType;"
            + "Lcom/mojang/blaze3d/vertex/BufferBuilder;)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderType;draw(Lcom/mojang/blaze3d/vertex/MeshData;)V"),
            require = 1)
    private void chimera$draw(RenderType type, MeshData mesh, Operation<Void> original) {
        MultiBufferSource.BufferSource source = (MultiBufferSource.BufferSource) (Object) this;
        if (!PackBatches.draw(source, type, mesh)) original.call(type, mesh);
    }
}
