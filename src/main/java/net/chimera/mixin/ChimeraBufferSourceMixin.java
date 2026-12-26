// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.HashMap;
import java.util.Map;
import net.chimera.render.shader.FamilyRenderType;
import net.chimera.render.shader.PackBatches;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Draws what a mod batches in a buffer source of its own with the pack's program (PackBatches). */
@Mixin(MultiBufferSource.BufferSource.class)
public abstract class ChimeraBufferSourceMixin {
    /** The pack's type for each started batch it draws. */
    @Unique
    private final Map<RenderType, FamilyRenderType> chimera$packTypes = new HashMap<>();

    @WrapOperation(method = "getBuffer", at = @At(value = "NEW",
            target = "Lcom/mojang/blaze3d/vertex/BufferBuilder;"), require = 2)
    private BufferBuilder chimera$widen(ByteBufferBuilder buffer, VertexFormat.Mode mode, VertexFormat format,
                                        Operation<BufferBuilder> original, @Local(argsOnly = true) RenderType type) {
        FamilyRenderType packType = PackBatches.start((MultiBufferSource.BufferSource) (Object) this, type);
        if (packType == null) {
            chimera$packTypes.remove(type);
            return original.call(buffer, mode, format);
        }
        chimera$packTypes.put(type, packType);
        return original.call(buffer, mode, packType.format());
    }

    @WrapOperation(method = "endBatch(Lnet/minecraft/client/renderer/RenderType;"
            + "Lcom/mojang/blaze3d/vertex/BufferBuilder;)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderType;draw(Lcom/mojang/blaze3d/vertex/MeshData;)V"),
            require = 1)
    private void chimera$draw(RenderType type, MeshData mesh, Operation<Void> original) {
        FamilyRenderType packType = chimera$packTypes.remove(type);
        if (packType == null) {
            original.call(type, mesh);
        } else {
            PackBatches.draw(packType, mesh);
        }
    }
}
