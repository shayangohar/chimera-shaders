// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.ChimeraRenderer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Marks where the camera's overlays end and the interface proper begins: Frame Generation takes the vignette and
 * its like as part of the frame, and what follows as interface.
 */
@Mixin(Gui.class)
public abstract class ChimeraFrameGenerationGuiMixin {
    @Inject(method = "renderCameraOverlays", at = @At("RETURN"))
    private void chimera$interfaceBegins(GuiGraphics graphics, DeltaTracker delta, CallbackInfo info) {
        ChimeraRenderer.afterCameraOverlays();
    }
}
