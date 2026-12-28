// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.systems.RenderSystem;
import net.chimera.render.FrameWaits;
import org.spongepowered.asm.mixin.Mixin;

/** Times the game's own frame limiter, without which a capped frame would seem to be all work. */
@Mixin(RenderSystem.class)
public abstract class ChimeraFrameLimitMixin {
    @WrapMethod(method = "limitDisplayFPS", require = 0)
    private static void chimera$timeLimit(int limit, Operation<Void> original) {
        long start = System.nanoTime();
        try {
            original.call(limit);
        } finally {
            FrameWaits.limited(System.nanoTime() - start);
        }
    }
}
