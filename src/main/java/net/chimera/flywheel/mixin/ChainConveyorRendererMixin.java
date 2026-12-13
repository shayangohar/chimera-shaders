// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.flywheel.chain.Chains;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Leaves a chain conveyor's chains to its instances once its visual draws them (Chains). */
@Pseudo
@Mixin(targets = "com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorRenderer")
abstract class ChainConveyorRendererMixin {
    @Inject(method = "renderChains", at = @At("HEAD"), cancellable = true)
    private void chimera$leaveChainsToInstances(@Coerce BlockEntity conveyor, PoseStack poses,
                                                MultiBufferSource buffers, int light, int overlay,
                                                CallbackInfo callback) {
        if (Chains.instanced(conveyor)) callback.cancel();
    }
}
