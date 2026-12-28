// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.ChunkReloadTimer;
import net.chimera.render.GpuTimer;
import net.chimera.render.FrameWaits;
import net.chimera.render.HostTerrain;
import net.chimera.render.TerrainCpu;
import net.vulkanmod.render.optimization.ChunkFrameDiagnostics;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.atomic.AtomicInteger;

/** Hands on each frame's waits and chunk work from Reforged's frame diagnostics, before they clear. */
@Mixin(value = ChunkFrameDiagnostics.class, remap = false)
public abstract class ChimeraFrameWaitsMixin {
    @Shadow
    private static long fenceWaitNanos;
    @Shadow
    private static long gpuWaitNanos;
    @Shadow
    private static long presentWaitNanos;
    @Shadow
    @Final
    private static AtomicInteger workerBuildsCompleted;
    @Shadow
    private static int uploadedSections;
    @Shadow
    private static long uploadedBytes;
    @Shadow
    private static int readyRebuilds;
    @Shadow
    private static int delayedRebuilds;

    @Inject(method = "recordGraphUpdate", at = @At("HEAD"), require = 1)
    private static void chimera$graphWalk(long nanos, CallbackInfo info) {
        if (GpuTimer.ENABLED) TerrainCpu.walkedGraph(nanos);
    }

    @Inject(method = "endFrame", at = @At("HEAD"), require = 1)
    private static void chimera$frameWaits(float frameMs, CallbackInfo info) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        long waited = FrameWaits.take(gpuWaitNanos + presentWaitNanos);
        if (pass != null) pass.frameWaited(waited);
        HostTerrain.frameWaited(waited);
        int built = workerBuildsCompleted.get();
        ChunkReloadTimer.levelFrame(built, uploadedSections, uploadedBytes, readyRebuilds + delayedRebuilds);
        if (!GpuTimer.ENABLED) return;
        GpuTimer.frameWaits(fenceWaitNanos, gpuWaitNanos, presentWaitNanos);
        GpuTimer.chunkWork(built, uploadedSections, uploadedBytes);
    }
}
