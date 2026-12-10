// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.ChimeraMod;
import net.chimera.gui.RenderScaleLock;
import net.chimera.gui.VsyncLock;
import net.vulkanmod.config.gui.OptionBlock;
import net.vulkanmod.config.option.Option;
import net.vulkanmod.config.option.OptionKeys;
import net.vulkanmod.config.option.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Locks the VulkanMod options Chimera overrides: Render Scale under a shader pack, VSync under Frame Generation. */
@Mixin(value = Options.class, remap = false)
public abstract class ChimeraVulkanOptionsMixin {
    @Inject(method = "getOtherOpts", at = @At("RETURN"), require = 1)
    private static void chimera$lockRenderScale(CallbackInfoReturnable<OptionBlock[]> result) {
        for (OptionBlock block : result.getReturnValue()) {
            for (Option<?> option : block.options()) {
                if (option.key().filter(OptionKeys.RENDER_SCALE::equals).isPresent()) {
                    RenderScaleLock.apply(option);
                    return;
                }
            }
        }
        ChimeraMod.LOGGER.warn("[chimera] VulkanMod's render scale option is gone, so it stays open under a pack");
    }

    @Inject(method = "getVideoOpts", at = @At("RETURN"), require = 1)
    private static void chimera$lockVsync(CallbackInfoReturnable<OptionBlock[]> result) {
        for (OptionBlock block : result.getReturnValue()) {
            for (Option<?> option : block.options()) {
                if (VsyncLock.matches(option)) {
                    VsyncLock.apply(option);
                    return;
                }
            }
        }
        ChimeraMod.LOGGER.warn("[chimera] VulkanMod's VSync option is gone, so it stays open under Frame Generation");
    }
}
