// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.shader.PipelineState;

/**
 * The global render state VulkanMod picks a pipeline variant from at bind. Chimera's fullscreen draws capture
 * it and restore it after, or they would inherit the last host draw's state; a glint's blend would square a
 * depth copy.
 */
public record HostPipelineState(
        boolean depthTest,
        boolean depthMask,
        int colorMask,
        boolean blendEnabled,
        int srcRgbFactor,
        int dstRgbFactor,
        int srcAlphaFactor,
        int dstAlphaFactor,
        int blendOp,
        boolean cullEnabled
) {
    public static HostPipelineState capture() {
        return new HostPipelineState(
                VRenderSystem.depthTest,
                VRenderSystem.depthMask,
                VRenderSystem.getColorMask(),
                PipelineState.blendInfo.enabled,
                PipelineState.blendInfo.srcRgbFactor,
                PipelineState.blendInfo.dstRgbFactor,
                PipelineState.blendInfo.srcAlphaFactor,
                PipelineState.blendInfo.dstAlphaFactor,
                PipelineState.blendInfo.blendOp,
                VRenderSystem.cull);
    }

    /** Opaque overwrite of every channel, no depth, no culling. */
    public static void prepareFullscreen() {
        VRenderSystem.disableDepthTest();
        VRenderSystem.depthMask(false);
        VRenderSystem.colorMask(true, true, true, true);
        VRenderSystem.disableBlend();
        VRenderSystem.disableCull();
    }

    public void restore() {
        VRenderSystem.depthTest = depthTest;
        VRenderSystem.depthMask = depthMask;
        VRenderSystem.colorMask((colorMask & 1) != 0, (colorMask & 2) != 0,
                (colorMask & 4) != 0, (colorMask & 8) != 0);
        if (blendEnabled) {
            VRenderSystem.enableBlend();
        } else {
            VRenderSystem.disableBlend();
        }
        PipelineState.blendInfo.srcRgbFactor = srcRgbFactor;
        PipelineState.blendInfo.dstRgbFactor = dstRgbFactor;
        PipelineState.blendInfo.srcAlphaFactor = srcAlphaFactor;
        PipelineState.blendInfo.dstAlphaFactor = dstAlphaFactor;
        PipelineState.blendInfo.blendOp = blendOp;
        VRenderSystem.cull = cullEnabled;
    }
}
