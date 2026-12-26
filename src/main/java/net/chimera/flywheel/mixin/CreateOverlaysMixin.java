// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.shader.PackBatches;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Has Create and Ponder draw their outlines, schematics, couplings and the symmetry wand's mirror with the block
 * entities while a pack draws, not after the particles: many packs light solids in the deferred passes between the
 * two, and show nothing of one drawn later. What the pack blends waits until the usual time (PackBatches). Colorwheel
 * moves the first three too.
 */
@Pseudo
@Mixin(targets = {"com.simibubi.create.foundation.events.ClientEvents",
        "com.simibubi.create.content.equipment.symmetryWand.SymmetryHandler",
        "net.createmod.ponder.NeoForgePonderClient$ClientEvents"}, remap = false)
abstract class CreateOverlaysMixin {
    /** Whether this frame's drawing is done but for what waits. */
    @Unique
    private static boolean chimera$drawn;

    /** The handler draws at AFTER_PARTICLES alone, so it is told that one early and another one then. */
    @ModifyExpressionValue(method = "onRenderWorld", at = @At(value = "INVOKE",
            target = "Lnet/neoforged/neoforge/client/event/RenderLevelStageEvent;getStage()"
                    + "Lnet/neoforged/neoforge/client/event/RenderLevelStageEvent$Stage;"))
    private static Stage chimera$drawEarly(Stage stage) {
        if (stage == Stage.AFTER_BLOCK_ENTITIES && ChimeraRenderer.packDraws()) {
            chimera$drawn = true;
            PackBatches.beginEarly();
            return Stage.AFTER_PARTICLES;
        }
        if (stage == Stage.AFTER_PARTICLES && chimera$drawn) {
            chimera$drawn = false;
            PackBatches.drawHeld();
            return Stage.AFTER_BLOCK_ENTITIES;
        }
        return stage;
    }

    @WrapMethod(method = "onRenderWorld")
    private static void chimera$endEarly(RenderLevelStageEvent event, Operation<Void> original) {
        try {
            original.call(event);
        } finally {
            PackBatches.endEarly();
        }
    }
}
