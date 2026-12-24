// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.engine_room.flywheel.lib.visual.AbstractBlockEntityVisual;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Gives a part on a ship the sky light that reaches the ship. Sable does so in the fourth method that reads light, and
 * covers these, funnels and glass pipes among them, in a shader that Chimera's light does not go through.
 */
@Pseudo
@Mixin(value = AbstractBlockEntityVisual.class, remap = false)
public abstract class PartLightMixin {
    @Shadow
    @Final
    protected BlockPos pos;

    @ModifyExpressionValue(method = {"computePackedLight",
            "relight(Lnet/minecraft/core/BlockPos;Ljava/util/Iterator;)V",
            "relight(Lnet/minecraft/core/BlockPos;Ljava/lang/Iterable;)V"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;getLightColor("
                    + "Lnet/minecraft/world/level/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;)I"))
    private int chimera$underSky(int light) {
        ClientSubLevel ship = Sable.HELPER.getContainingClient(pos);
        return ship == null ? light : ship.scaleLightColor(light);
    }
}
