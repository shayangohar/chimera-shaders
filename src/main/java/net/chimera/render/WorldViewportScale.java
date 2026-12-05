// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkViewport;

/**
 * Viewports and scissor boxes on the world target while it renders smaller than the window. The game gives them
 * in window pixels. VulkanMod scales viewports from a logical size until the pass ends, so each bind of the world
 * target sets it; Chimera scales the scissor and VulkanMod's viewport reset, which VulkanMod leaves unscaled.
 */
public final class WorldViewportScale {
    private WorldViewportScale() {}

    /** Whether {@code framebuffer} is the world target. */
    public static boolean isWorldTarget(Framebuffer framebuffer) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        return framebuffer != null && pass != null && framebuffer == pass.targets.hdrFramebuffer;
    }

    /**
     * Whether VulkanMod may scale viewports onto {@code framebuffer}. While Chimera's pass draws, only onto the
     * world target, since VulkanMod restores a logical size around other passes; its own pass keeps its scaling.
     */
    public static boolean mayScale(Framebuffer framebuffer) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        return mayScale(pass != null && Renderer.getInstance().getMainPass() == pass, isWorldTarget(framebuffer));
    }

    static boolean mayScale(boolean chimeraPassDraws, boolean worldTarget) {
        return !chimeraPassDraws || worldTarget;
    }

    /**
     * After {@code framebuffer} binds: on the world target below the window's size, viewports are in window
     * pixels until the pass ends. VulkanMod's full viewport and scissor from the bind are reissued in them.
     */
    public static void afterBind(Framebuffer framebuffer) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (pass == null || !pass.targets.rendersBelowOutput(framebuffer)) return;
        Framebuffer output = pass.targets.compositeFramebuffer;
        Renderer.setViewportScale(output.getWidth(), output.getHeight());
        try (MemoryStack stack = MemoryStack.stackPush()) {
            setFullViewport(framebuffer, stack);
        }
        Renderer.applyScissor();
    }

    /** Sets a viewport over all of {@code framebuffer}, the bound one, in the units VulkanMod scales from. */
    public static void setFullViewport(Framebuffer framebuffer, MemoryStack stack) {
        Renderer renderer = Renderer.getInstance();
        if (scalesOnto(framebuffer)) {
            Renderer.setViewport(0, 0, renderer.getViewportLogicalWidth(), renderer.getViewportLogicalHeight(), stack);
        } else {
            Renderer.setViewport(0, 0, framebuffer.getWidth(), framebuffer.getHeight(), stack);
        }
    }

    /** Scales a viewport VulkanMod sets in window pixels without scaling, such as its reset after a post chain. */
    public static void scaleViewport(VkViewport viewport) {
        Framebuffer bound = ChimeraMainPass.boundFramebuffer();
        if (!scalesOnto(bound)) return;
        Renderer renderer = Renderer.getInstance();
        int logicalWidth = renderer.getViewportLogicalWidth();
        int logicalHeight = renderer.getViewportLogicalHeight();
        viewport.x(scale(Math.round(viewport.x()), logicalWidth, bound.getWidth()))
                .y(scale(Math.round(viewport.y()), logicalHeight, bound.getHeight()))
                .width(scale(Math.round(viewport.width()), logicalWidth, bound.getWidth()))
                .height(scale(Math.round(viewport.height()), logicalHeight, bound.getHeight()));
    }

    /** Rebuilds VulkanMod's scissor from the GL box, in window pixels, while viewports scale to the world target. */
    public static void scaleScissor(VkRect2D scissor) {
        if (!Renderer.isScissorEnabled()) return;
        Framebuffer bound = ChimeraMainPass.boundFramebuffer();
        if (!scalesOnto(bound)) return;
        Renderer renderer = Renderer.getInstance();
        int[] rect = scissor(Renderer.getScissorBox(0), Renderer.getScissorBox(1), Renderer.getScissorBox(2),
                Renderer.getScissorBox(3), renderer.getViewportLogicalWidth(), renderer.getViewportLogicalHeight(),
                bound.getWidth(), bound.getHeight(), Renderer.isRasterRowsBottomUp());
        scissor.offset().set(rect[0], rect[1]);
        scissor.extent().set(rect[2], rect[3]);
    }

    /** Whether VulkanMod scales viewports onto {@code framebuffer} now, as limited to the world target. */
    private static boolean scalesOnto(Framebuffer framebuffer) {
        Renderer renderer = Renderer.getInstance();
        return isWorldTarget(framebuffer) && scales(framebuffer.getWidth(), framebuffer.getHeight(),
                renderer.getViewportLogicalWidth(), renderer.getViewportLogicalHeight());
    }

    /** VulkanMod's test for scaling viewports from a logical size onto a framebuffer. */
    static boolean scales(int framebufferWidth, int framebufferHeight, int logicalWidth, int logicalHeight) {
        return logicalWidth > 0 && logicalHeight > 0
                && (framebufferWidth != logicalWidth || framebufferHeight != logicalHeight);
    }

    /**
     * One coordinate from logical to framebuffer pixels, rounded as VulkanMod rounds viewports but half away from
     * zero, so a flipped viewport's y and height stay opposite.
     */
    static int scale(long value, int logical, int framebuffer) {
        int magnitude = Math.round(Math.abs((float) value) * ((float) framebuffer / (float) logical));
        return value < 0 ? -magnitude : magnitude;
    }

    /**
     * VulkanMod's applyScissor for a GL box in logical pixels: each edge scaled, then clamped to the framebuffer.
     * Returns the Vulkan offset and extent.
     */
    static int[] scissor(int x, int y, int width, int height, int logicalWidth, int logicalHeight,
                         int framebufferWidth, int framebufferHeight, boolean rowsBottomUp) {
        int left = edge(x, logicalWidth, framebufferWidth);
        int right = edge((long) x + Math.max(0, width), logicalWidth, framebufferWidth);
        int bottom = edge(y, logicalHeight, framebufferHeight);
        int top = edge((long) y + Math.max(0, height), logicalHeight, framebufferHeight);
        return new int[] {left, rowsBottomUp ? bottom : framebufferHeight - top,
                Math.max(0, right - left), Math.max(0, top - bottom)};
    }

    private static int edge(long value, int logical, int framebuffer) {
        return Math.max(0, Math.min(framebuffer, scale(value, logical, framebuffer)));
    }
}
