// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.mixin;

import net.chimera.render.BlockEntityVisuals;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.vulkanmod.render.chunk.build.task.BuildTask;
import net.vulkanmod.render.chunk.build.task.CompileResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Flywheel's SectionCompilerMixin for VulkanMod's chunk builder: a compiled section offers each block entity to the
 * instancing library, and one it draws is left out of the section's renderer list. Without this a block entity
 * lost its visual at every level renderer reload, and one whose renderer draws regardless was drawn twice.
 */
@Mixin(value = BuildTask.class, remap = false)
public abstract class ChimeraVisualizedBlockEntityMixin {
    @Inject(method = "handleBlockEntity", at = @At("HEAD"), cancellable = true, require = 1)
    private void chimera$visualized(CompileResult result, BlockEntity blockEntity, CallbackInfo ci) {
        if (BlockEntityVisuals.claim(blockEntity)) ci.cancel();
    }
}
