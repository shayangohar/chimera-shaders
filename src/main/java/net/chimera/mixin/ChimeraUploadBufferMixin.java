// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.chimera.render.vertex.TerrainFaces;
import net.vulkanmod.render.chunk.build.UploadBuffer;
import net.vulkanmod.render.vertex.TerrainBufferBuilder;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.ByteBuffer;

/** Copies an opaque mesh grouped by facing, in place of VulkanMod's plain clone. */
@Mixin(value = UploadBuffer.class, remap = false)
public abstract class ChimeraUploadBufferMixin implements TerrainFaces.Upload {
    @Unique private int[] chimera$faceEnds;
    @Unique private long chimera$bounds;

    @Override
    public int[] chimera$faceEnds() {
        return chimera$faceEnds;
    }

    @Override
    public long chimera$bounds() {
        return chimera$bounds;
    }

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/vulkanmod/render/chunk/util/BufferUtil;clone(Ljava/nio/ByteBuffer;)Ljava/nio/ByteBuffer;"))
    private ByteBuffer chimera$groupFaces(ByteBuffer source, Operation<ByteBuffer> original,
                                         @Local(argsOnly = true) TerrainBufferBuilder.RenderedBuffer mesh) {
        var state = mesh.drawState();
        if (!state.sequentialIndex() || state.vertexCount() % 4 != 0) return original.call(source);
        var builder = ((ChimeraRenderedBufferAccessor) mesh).chimera$builder();
        TerrainFaces faces = ((TerrainFaces.Source) builder).chimera$faces();
        if (faces == null) return original.call(source);

        ByteBuffer copy = MemoryUtil.memAlloc(source.remaining());
        try {
            chimera$faceEnds = faces.copy(source, copy, state.vertexSize() * 4);
            chimera$bounds = faces.bounds();
            return copy;
        } catch (RuntimeException | Error failure) {
            MemoryUtil.memFree(copy);
            throw failure;
        }
    }
}
