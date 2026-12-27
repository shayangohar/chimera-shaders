// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh.mixin;

import net.chimera.dh.DhMod;
import net.chimera.dh.DistantHorizons;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Has LODs drawn after the sky, once the fog for terrain is known, and before any terrain. A shadow map that they cast
 * into is drawn before the sky. Without a pack, the terrain fades into them once its solid layers are drawn, and again
 * once its water is.
 */
@Mixin(LevelRenderer.class)
abstract class LodPassMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void chimera$beginLods(DeltaTracker deltaTracker, boolean renderBlockOutline, Camera camera,
                                   GameRenderer gameRenderer, LightTexture lightTexture, Matrix4f modelView,
                                   Matrix4f projection, CallbackInfo ci) {
        if (!DhMod.running()) return;
        DistantHorizons.beginLevel(modelView, projection, deltaTracker.getGameTimeDeltaPartialTick(false));
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;renderSectionLayer("
                    + "Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
            ordinal = 0))
    private void chimera$drawLods(DeltaTracker deltaTracker, boolean renderBlockOutline, Camera camera,
                                  GameRenderer gameRenderer, LightTexture lightTexture, Matrix4f modelView,
                                  Matrix4f projection, CallbackInfo ci) {
        if (!DhMod.running()) return;
        DistantHorizons.drawLods(modelView, projection, deltaTracker.getGameTimeDeltaPartialTick(false));
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE_STRING", args = "ldc=entities",
            target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V"))
    private void chimera$fadeTerrain(CallbackInfo ci) {
        if (DhMod.running()) DistantHorizons.fade(false);
    }

    /** Tripwire comes right after the water, wherever the graphics setting has that drawn. */
    @Inject(method = "renderLevel", at = @At(value = "INVOKE_STRING", args = "ldc=string",
            target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V"))
    private void chimera$fadeWater(CallbackInfo ci) {
        if (DhMod.running()) DistantHorizons.fade(true);
    }
}
