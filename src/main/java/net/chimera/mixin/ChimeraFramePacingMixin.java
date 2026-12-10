// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.framegen.FrameGeneration;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tells Reflex where the game's frame starts and where its ticks give way to drawing. */
@Mixin(Minecraft.class)
public abstract class ChimeraFramePacingMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void chimera$frameStart(boolean renderLevel, CallbackInfo info) {
        FrameGeneration.frameStart();
    }

    @Inject(method = "runTick", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/GameRenderer;render(Lnet/minecraft/client/DeltaTracker;Z)V"))
    private void chimera$renderStart(boolean renderLevel, CallbackInfo info) {
        FrameGeneration.renderStart();
    }
}
