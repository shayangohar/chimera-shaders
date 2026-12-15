// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.chimera.render.ChunkLoading;
import net.vulkanmod.render.chunk.graph.SectionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Lifts the counts on the sections a frame queues and looks at; its time budget and the full task queue remain. */
@Mixin(value = SectionGraph.class, remap = false)
public abstract class ChimeraSectionScheduleMixin {
    @ModifyExpressionValue(method = "schedulePendingRebuilds", at = {
            @At(value = "INVOKE", target = "Lnet/vulkanmod/render/optimization/AdaptiveChunkUploadBudget;"
                    + "chooseRebuildScheduleBudget(I)I"),
            @At(value = "INVOKE", target = "Lnet/vulkanmod/render/optimization/ChunkSchedulingPolicy;"
                    + "fixedRebuildScheduleBudget(I)I"),
            @At(value = "CONSTANT", args = "intValue=64")}, require = 3)
    private int chimera$liftCount(int count) {
        return ChunkLoading.perFrame(count);
    }
}
