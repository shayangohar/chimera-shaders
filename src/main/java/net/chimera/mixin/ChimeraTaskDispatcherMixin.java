// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.chimera.render.ChunkLoading;
import net.vulkanmod.render.chunk.build.TaskDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Lifts the count on a frame's section uploads, whose time and byte budgets remain, and adds builders on Auto. */
@Mixin(value = TaskDispatcher.class, remap = false)
public abstract class ChimeraTaskDispatcherMixin {
    @ModifyReturnValue(method = "getMaxUploadsPerFrame", at = @At("RETURN"))
    private int chimera$liftCeiling(int ceiling) {
        return ChunkLoading.perFrame(ceiling);
    }

    @ModifyExpressionValue(method = "createThreads(IZ)V", at = @At(value = "INVOKE",
            target = "Lnet/vulkanmod/render/optimization/ChunkSchedulingPolicy;resolveBuilderThreadCount(IIZ)I"))
    private int chimera$autoBuilders(int threads, @Local(argsOnly = true) int configured) {
        return configured <= 0 ? ChunkLoading.builders(threads) : threads;
    }
}
