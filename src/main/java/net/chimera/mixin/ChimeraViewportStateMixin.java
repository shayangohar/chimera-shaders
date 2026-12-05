// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.chimera.render.ChimeraRasterOrientation;
import net.chimera.render.WorldViewportScale;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkViewport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The viewport and scissor rectangles VulkanMod hands Vulkan. Chimera flips them in its GL-oriented passes to
 * keep GL row order, and fits window-pixel ones to the world target while it renders smaller (WorldViewportScale).
 * Reforged still records the rectangles it was asked for, since its render-state snapshots restore them and a
 * world model drawn under an open screen takes such a snapshot.
 */
@Mixin(value = Renderer.class, remap = false)
public abstract class ChimeraViewportStateMixin {

    // only the world target scales, whatever logical size Reforged restores around another pass
    @ModifyReturnValue(method = "shouldScaleViewportToBoundFramebuffer", at = @At("RETURN"), require = 1)
    private boolean chimera$scaleOnlyWorldTarget(boolean scales,
                                                 @Local(argsOnly = true) Framebuffer framebuffer) {
        return scales && WorldViewportScale.isWorldTarget(framebuffer);
    }

    @WrapOperation(method = "setViewport(IIIILorg/lwjgl/system/MemoryStack;)V",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/VK10;vkCmdSetViewport("
                    + "Lorg/lwjgl/vulkan/VkCommandBuffer;ILorg/lwjgl/vulkan/VkViewport$Buffer;)V"), require = 1)
    private static void chimera$glViewport(VkCommandBuffer commandBuffer, int first, VkViewport.Buffer viewports,
                                           Operation<Void> original) {
        chimera$flipIfGlOriented(viewports.get(0));
        original.call(commandBuffer, first, viewports);
    }

    // the reset covers the swapchain in window pixels, unscaled; a post chain ends with it
    @WrapOperation(method = "resetViewport",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/VK10;vkCmdSetViewport("
                    + "Lorg/lwjgl/vulkan/VkCommandBuffer;ILorg/lwjgl/vulkan/VkViewport$Buffer;)V"), require = 1)
    private static void chimera$resetViewport(VkCommandBuffer commandBuffer, int first, VkViewport.Buffer viewports,
                                              Operation<Void> original) {
        WorldViewportScale.scaleViewport(viewports.get(0));
        chimera$flipIfGlOriented(viewports.get(0));
        original.call(commandBuffer, first, viewports);
    }

    // applyScissor issues the full framebuffer while the scissor test is off, else the box in Vulkan rows
    @WrapOperation(method = "applyScissor()V", at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/VK10;"
            + "vkCmdSetScissor(Lorg/lwjgl/vulkan/VkCommandBuffer;ILorg/lwjgl/vulkan/VkRect2D$Buffer;)V"), require = 2)
    private static void chimera$glScissor(VkCommandBuffer commandBuffer, int first, VkRect2D.Buffer scissors,
                                          Operation<Void> original) {
        VkRect2D scissor = scissors.get(0);
        WorldViewportScale.scaleScissor(scissor);
        if (ChimeraRasterOrientation.boundPassGlOriented()) {
            int height = Renderer.getBoundFramebufferHeight();
            scissor.offset().y(height - scissor.offset().y() - scissor.extent().height());
        }
        original.call(commandBuffer, first, scissors);
    }

    @Unique
    private static void chimera$flipIfGlOriented(VkViewport viewport) {
        if (ChimeraRasterOrientation.boundPassGlOriented()) {
            viewport.y(viewport.y() + viewport.height()).height(-viewport.height());
        }
    }
}
