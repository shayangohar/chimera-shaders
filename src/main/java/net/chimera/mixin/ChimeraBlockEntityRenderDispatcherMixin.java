// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;

/**
 * While a block entity renders, its block state's block.properties id is blockEntityId, as in Iris. Wrapped whole:
 * EntityCulling cancels the method, and an id left behind would draw every mob after it as a block entity.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class ChimeraBlockEntityRenderDispatcherMixin {
    @WrapMethod(method = "render")
    private <E extends BlockEntity> void chimera$ownIds(E blockEntity, float partialTick, PoseStack poses,
                                                        MultiBufferSource buffers, Operation<Void> original) {
        ChimeraEntityBridge.beginBlockEntity(ChimeraTerrainPipelines.blockStateId(blockEntity.getBlockState()),
                blockEntity);
        try {
            original.call(blockEntity, partialTick, poses, buffers);
        } finally {
            ChimeraEntityBridge.endContext();
        }
    }
}
