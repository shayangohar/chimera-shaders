// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import net.chimera.flywheel.FlywheelBackend;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Offers the shadow pass the same context Flywheel will draw after entities. */
@Mixin(targets = "dev.engine_room.flywheel.impl.visualization.VisualizationManagerImpl", remap = false)
abstract class VisualizationManagerMixin {
    @Inject(method = "beginFrame(Ldev/engine_room/flywheel/api/backend/RenderContext;)V", at = @At("RETURN"))
    private void chimera$beginFrame(RenderContext context, CallbackInfo ci) {
        FlywheelBackend.beginFrame((VisualizationManager) (Object) this, context);
    }
}
