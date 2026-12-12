// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import dev.engine_room.flywheel.lib.model.SimpleQuadMesh;
import net.chimera.flywheel.BakedBlocks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Hands each buffer's blocks on to the mesh it becomes. */
@Mixin(targets = "dev.engine_room.flywheel.lib.model.baked.MeshEmitter", remap = false)
abstract class MeshEmitterMixin {
    @Shadow
    private BufferBuilder[] bufferBuilders;

    @WrapOperation(method = "end", at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/lib/model/baked/MeshHelper;blockVerticesToMesh("
                    + "Lcom/mojang/blaze3d/vertex/MeshData;Ljava/lang/String;)"
                    + "Ldev/engine_room/flywheel/lib/model/SimpleQuadMesh;"))
    private SimpleQuadMesh chimera$meshed(MeshData built, String name, Operation<SimpleQuadMesh> original,
                                          @Local int index) {
        SimpleQuadMesh mesh = original.call(built, name);
        BakedBlocks.meshed(bufferBuilders[index], mesh);
        return mesh;
    }
}
