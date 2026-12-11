// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import dev.engine_room.flywheel.lib.model.SimpleQuadMesh;
import net.chimera.flywheel.BakedBlocks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Hands each buffer's blocks on to the mesh it becomes. */
@Mixin(targets = "dev.engine_room.flywheel.lib.model.baked.MeshEmitter", remap = false)
abstract class MeshEmitterMixin {
    @WrapOperation(method = "end", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/BufferBuilder;build()Lcom/mojang/blaze3d/vertex/MeshData;"),
            require = 1)
    private MeshData chimera$built(BufferBuilder buffer, Operation<MeshData> original) {
        MeshData built = original.call(buffer);
        BakedBlocks.built(buffer, built != null);
        return built;
    }

    @WrapOperation(method = "end", at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/lib/model/baked/MeshHelper;blockVerticesToMesh("
                    + "Lcom/mojang/blaze3d/vertex/MeshData;Ljava/lang/String;)"
                    + "Ldev/engine_room/flywheel/lib/model/SimpleQuadMesh;"), require = 1)
    private SimpleQuadMesh chimera$meshed(MeshData built, String name, Operation<SimpleQuadMesh> original) {
        SimpleQuadMesh mesh = original.call(built, name);
        BakedBlocks.meshed(mesh);
        return mesh;
    }
}
