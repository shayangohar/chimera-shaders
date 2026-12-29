// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.chimera.render.ChimeraHandRenderer;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.ChimeraShadowCasters;
import net.chimera.render.GpuTimer;
import net.chimera.render.SecondView;
import net.chimera.render.shader.ExpectedDraws;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.vulkanmod.vulkan.Renderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The frame's start, the first-person hand around Chimera's frame, and the frame's end before the interface.
 * Vanilla's depth clear before the hand records into the bound framebuffer, so when the world resolve left none
 * bound the output reopens with a depth-clearing pass.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererDepthMixin {
    @Inject(method = "render", at = @At("HEAD"), require = 1)
    private void chimera$beginFrame(DeltaTracker timer, boolean renderLevel, CallbackInfo callback) {
        SecondView.beginFrame(Minecraft.getInstance().getMainRenderTarget());
    }

    @WrapOperation(method = "renderItemInHand", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;"
                    + "renderHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;"
                    + "Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;"
                    + "Lnet/minecraft/client/player/LocalPlayer;I)V"), require = 1)
    private void chimera$skipLateHand(ItemInHandRenderer renderer, float tick, PoseStack poses,
                                      MultiBufferSource.BufferSource buffers, LocalPlayer player, int light,
                                      Operation<Void> original) {
        if (!ChimeraHandRenderer.diverted()) original.call(renderer, tick, poses, buffers, player, light);
    }

    /**
     * Frame Generation takes the frame between the world and the interface: at the main target's bind for the
     * interface, after the glowing outlines and the spectator's effect, which draw once renderLevel returns.
     */
    @Inject(method = "render", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;bindWrite(Z)V"), require = 1)
    private void chimera$afterLevel(DeltaTracker timer, boolean renderLevel, CallbackInfo callback) {
        ChimeraRenderer.afterLevel();
        GpuTimer.push("gui");
    }

    /** The hand and shadow-caster renderers close with the game renderer, before VulkanMod's pipeline cache goes. */
    @Inject(method = "close", at = @At("HEAD"), require = 1)
    private void chimera$destroyRenderers(CallbackInfo callback) {
        ChimeraHandRenderer.destroy();
        ChimeraShadowCasters.destroy();
        ExpectedDraws.stop();
    }

    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;clear(IZ)V"), require = 1)
    private void chimera$clearHandDepth(int mask, boolean checkError, Operation<Void> original) {
        if (ChimeraRenderer.segmentsActive() && Renderer.getInstance().getBoundRenderPass() == null) {
            ChimeraMainPass pass = ChimeraRenderer.getMainPass();
            pass.requestPendingDepthClear();
            pass.reopenWithPendingClear();
            return;
        }
        original.call(mask, checkError);
    }
}
