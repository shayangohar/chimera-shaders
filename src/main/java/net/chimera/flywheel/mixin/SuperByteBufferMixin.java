// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.shader.ChimeraEntityBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Answers for Iris when Create asks whether a pack is in use before it shades a model itself, as it does schematics
 * and couplings: the pack lights those in the level. Ponder's scenes keep their shade.
 */
@Pseudo
@Mixin(targets = "net.createmod.catnip.render.ShadeSeparatingSuperByteBuffer", remap = false)
abstract class SuperByteBufferMixin {
    @ModifyExpressionValue(method = "renderInto", at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/lib/util/ShadersModHelper;isShaderPackInUse()Z"))
    private boolean chimera$packShades(boolean inUse) {
        return inUse || ChimeraEntityBridge.renderingLevel() && ChimeraRenderer.packDraws();
    }
}
