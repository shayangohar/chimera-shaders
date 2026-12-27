// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing.hooks;

import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.mixin.CancelledRenderTest;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Leaves out a block entity as the EntityCulling mod does. */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class CullBlockEntityMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void test$cull(BlockEntity blockEntity, float partialTick, PoseStack poses, MultiBufferSource buffers,
                           CallbackInfo callback) {
        CancelledRenderTest.cancelled++;
        callback.cancel();
    }
}
