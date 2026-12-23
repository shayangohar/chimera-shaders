// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable.mixin;

import net.chimera.sable.Ships;
import net.vulkanmod.render.chunk.build.TaskDispatcher;
import net.vulkanmod.render.chunk.build.task.ChunkTask;
import net.vulkanmod.render.chunk.build.task.CompileResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Takes ships' finished meshes out of the world's upload queue. */
@Mixin(value = TaskDispatcher.class, remap = false)
public abstract class ShipResultsMixin {
    @Inject(method = "scheduleSectionUpdate", at = @At("HEAD"), cancellable = true)
    private void chimera$shipFinished(CompileResult result, ChunkTask task, CallbackInfoReturnable<Boolean> callback) {
        if (!Ships.holds(result)) return;
        Ships.finished(result);
        callback.setReturnValue(true);
    }
}
