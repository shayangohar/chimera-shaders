// SPDX-License-Identifier: LGPL-3.0-only

package dev.simulated_team.simulated.mixin.creative_tab_sections;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

/** Stands in for the mixin of this name in Create Aeronautics: a sprite that isn't playing keeps its frame. */
@Mixin(targets = "net.minecraft.client.renderer.texture.SpriteContents$Ticker")
abstract class SpriteContentsTickerMixin {
    @Unique
    private boolean simulated$playing = true;

    @WrapOperation(method = "tickAndUpload", at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD,
            target = "Lnet/minecraft/client/renderer/texture/SpriteContents$Ticker;frame:I"))
    private void simulated$putField(@Coerce Object ticker, int frame, Operation<Void> original) {
        if (simulated$playing) original.call(ticker, frame);
    }

    public void simulated$setPlaying(boolean playing) {
        simulated$playing = playing;
    }
}
