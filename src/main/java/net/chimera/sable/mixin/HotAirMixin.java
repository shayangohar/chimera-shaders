// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import foundry.veil.api.event.VeilRenderLevelStageEvent.Stage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Tints the inside of Aeronautics' balloons once all blocks are drawn. It does so after the solid ones, but VulkanMod
 * draws the world's solid blocks along with the cutout ones, so they covered the tint.
 */
@Pseudo
@Mixin(targets = "dev.eriksonn.aeronautics.content.blocks.hot_air.balloon.effect.ClientBalloonEffectRenderer",
        remap = false)
public abstract class HotAirMixin {
    @ModifyExpressionValue(method = "onRenderLevelStage", at = @At(value = "FIELD",
            target = "Lfoundry/veil/api/event/VeilRenderLevelStageEvent$Stage;AFTER_SOLID_BLOCKS:"
                    + "Lfoundry/veil/api/event/VeilRenderLevelStageEvent$Stage;"), require = 0)
    private static Stage chimera$afterAllBlocks(Stage solid) {
        return Stage.AFTER_CUTOUT_BLOCKS;
    }
}
