// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.GpuTimer;
import net.vulkanmod.vulkan.Synchronization;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tells the GPU timer who adds each fence the render thread waits on before its next submit. */
@Mixin(value = Synchronization.class, remap = false)
public abstract class ChimeraFenceSourceMixin {
    @Inject(method = "addFence", at = @At("HEAD"), require = 1)
    private void chimera$fenceSource(long fence, CallbackInfo info) {
        if (GpuTimer.ENABLED) GpuTimer.fenceAdded();
    }
}
