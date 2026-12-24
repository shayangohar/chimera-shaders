// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.chimera.render.ChimeraRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Answers Simulated and Aeronautics for Iris when they ask whether a shader pack is in use: for where the physics
 * staff's beam and the plunger's rope leave the hand, how the staff glows, and whether hot air shows, which it does not
 * under a pack. Left alone when a release asks another way.
 */
@Pseudo
@Mixin(targets = {"dev.simulated_team.simulated.content.physics_staff.PhysicsStaffItemRenderer",
        "dev.simulated_team.simulated.content.entities.launched_plunger.LaunchedPlungerEntityRenderer",
        "dev.eriksonn.aeronautics.content.blocks.hot_air.balloon.effect.ClientBalloonEffectRenderer"}, remap = false)
public abstract class PackQuestionMixin {
    /** The first look at the field in each, which decides whether Iris is asked. */
    @ModifyExpressionValue(method = {"getFirstPersonFocusPos", "render", "onRenderLevelStage"}, at = @At(
            value = "FIELD", target = "Lfoundry/veil/Veil;IRIS:Z", ordinal = 0), require = 0)
    private static boolean chimera$ask(boolean iris) {
        return iris || ChimeraRenderer.packProjectionActive();
    }

    @WrapOperation(method = {"render", "onRenderLevelStage"}, at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/Iris;isPackInUseQuick()Z"), require = 0)
    private static boolean chimera$answer(Operation<Boolean> original) {
        return ChimeraRenderer.packProjectionActive();
    }

    /** The point is taken back out of the hand's matrices, which are the pack's only when it draws the hand. */
    @WrapOperation(method = "getFirstPersonFocusPos", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/Iris;isPackInUseQuick()Z"), require = 0)
    private static boolean chimera$answerForHand(Operation<Boolean> original) {
        return ChimeraRenderer.packProjectionActive() && !ChimeraRenderer.packLacksHand();
    }
}
