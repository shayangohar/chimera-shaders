// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import net.chimera.render.FrameWaits;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Times the game's own frame limiter, without which a capped frame would seem to be all work. */
@Mixin(RenderSystem.class)
public abstract class ChimeraFrameLimitMixin {
    @Inject(method = "limitDisplayFPS", at = @At("HEAD"), require = 0)
    private static void chimera$limitStarts(int limit, CallbackInfo info) {
        FrameWaits.limitStarts();
    }

    @Inject(method = "limitDisplayFPS", at = @At("RETURN"), require = 0)
    private static void chimera$limitEnds(int limit, CallbackInfo info) {
        FrameWaits.limitEnds();
    }
}
