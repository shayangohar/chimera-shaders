// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.mojang.blaze3d.platform.Window;
import net.chimera.framegen.FrameGeneration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stops Frame Generation ahead of a fullscreen change, as NVIDIA asks before a window changes; a resize the player
 * drags has happened by the time the game hears of it, and stops with its new swapchain.
 */
@Mixin(Window.class)
public abstract class ChimeraFrameGenerationWindowMixin {
    @Inject(method = "setMode", at = @At("HEAD"))
    private void chimera$stopGeneration(CallbackInfo info) {
        FrameGeneration.windowChanging();
    }
}
