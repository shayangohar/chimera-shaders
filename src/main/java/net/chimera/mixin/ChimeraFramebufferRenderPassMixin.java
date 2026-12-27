// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRasterOrientation;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.WorldViewportScale;
import net.chimera.render.shader.PackGeometryContext;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import net.vulkanmod.vulkan.framebuffer.RenderPass;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * While a pack geometry window is pending, VulkanMod's render pass opens it instead: dynamic rendering into
 * the pack's attachments, in the replaced pass's row order. It ends where VulkanMod ends its render pass.
 * Either way, a smaller world target takes window-pixel viewports from its bind. A framebuffer a mod binds inside
 * the window opens as itself, and the pack's again after it.
 */
@Mixin(value = Framebuffer.class, remap = false)
public abstract class ChimeraFramebufferRenderPassMixin {
    @Shadow
    public abstract int getWidth();

    @Shadow
    public abstract int getHeight();

    @Inject(method = "beginRenderPass", at = @At("HEAD"), cancellable = true, require = 1)
    private void chimera$beginPackGeometry(VkCommandBuffer commandBuffer, RenderPass renderPass, MemoryStack stack,
                                            CallbackInfo callback) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (!PackGeometryContext.active() || pass != null && !pass.opensWindows((Framebuffer) (Object) this)) return;
        Renderer renderer = Renderer.getInstance();
        renderer.setBoundRenderPass(PackGeometryContext.beginRendering(commandBuffer, stack,
                ChimeraRasterOrientation.isGlOriented(renderPass)));
        renderer.setBoundFramebuffer((Framebuffer) (Object) this);
        // as the replaced beginRenderPass does: the scissor box is GL state, so reapply it
        Renderer.setViewport(0, 0, getWidth(), getHeight());
        Renderer.applyScissor();
        WorldViewportScale.afterBind((Framebuffer) (Object) this);
        callback.cancel();
    }

    @Inject(method = "beginRenderPass", at = @At("RETURN"), require = 1)
    private void chimera$scaleWorldViewports(VkCommandBuffer commandBuffer, RenderPass renderPass, MemoryStack stack,
                                             CallbackInfo callback) {
        WorldViewportScale.afterBind((Framebuffer) (Object) this);
    }
}
