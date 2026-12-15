// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.GpuTimer;
import net.vulkanmod.render.optimization.ChunkFrameDiagnostics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hands the GPU timer each frame's render-thread waits from Reforged's frame diagnostics, before they clear. */
@Mixin(value = ChunkFrameDiagnostics.class, remap = false)
public abstract class ChimeraFrameWaitsMixin {
    @Shadow
    private static long fenceWaitNanos;
    @Shadow
    private static long gpuWaitNanos;
    @Shadow
    private static long presentWaitNanos;

    @Inject(method = "endFrame", at = @At("HEAD"), require = 1)
    private static void chimera$frameWaits(float frameMs, CallbackInfo info) {
        if (GpuTimer.ENABLED) GpuTimer.frameWaits(fenceWaitNanos, gpuWaitNanos, presentWaitNanos);
    }
}
