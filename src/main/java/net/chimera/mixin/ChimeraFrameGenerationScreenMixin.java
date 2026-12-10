// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.ChimeraRenderer;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tells Frame Generation when a screen has blurred the frame under it, which the frame it was handed lacks. */
@Mixin(Screen.class)
public abstract class ChimeraFrameGenerationScreenMixin {
    @Inject(method = "renderBlurredBackground", at = @At("RETURN"))
    private void chimera$blurred(float partialTick, CallbackInfo info) {
        ChimeraRenderer.afterScreenBlur();
    }
}
