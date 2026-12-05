// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.dlss.DlssFeature;
import net.chimera.dlss.DlssUpscale;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static org.lwjgl.vulkan.VK10.*;

/**
 * DLSS from the pack's last world image to the window. Owns the window-size image DLSS writes and the
 * render-size motion vectors it reads, made on first use and remade when a size changes.
 */
final class PackFinalUpscale {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private final ChimeraMainPass pass;
    private DlssFeature feature;
    private VulkanImage motion;
    private VulkanImage output;

    PackFinalUpscale(ChimeraMainPass pass) {
        this.pass = pass;
    }

    /** Hands the frame a DLSS instance, or none; its owner releases it. */
    void use(DlssFeature feature) {
        this.feature = feature;
    }

    /** Whether DLSS upscales {@code source} this frame: it is on, and sized for this image and the window. */
    boolean runs(VulkanImage source) {
        Framebuffer window = pass.targets.compositeFramebuffer;
        return this.feature != null && window != null
                && this.feature.fits(source.width, source.height, window.getWidth(), window.getHeight());
    }

    /**
     * The image the resolve draws: {@code source} upscaled to the window by DLSS, or {@code source} itself, which
     * the resolve stretches, when DLSS doesn't run or fails. A run ends the open render pass.
     */
    VulkanImage upscale(VkCommandBuffer command, VulkanImage source) {
        if (!runs(source)) return source;
        Framebuffer window = pass.targets.compositeFramebuffer;
        DlssFeature dlss = this.feature;
        Renderer.getInstance().endRenderPass(command);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            prepareImages(stack, command, source.width, source.height, window.getWidth(), window.getHeight());
            source.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VulkanImage depth = pass.depth.sampledHdrDepth(stack, command);
            int outputLayout = this.output.getCurrentLayout();
            // the record leaves the output sampled, even when DLSS fails
            this.output.setCurrentLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            DlssUpscale.record(command, dlss, colour(source), new DlssFeature.Image(depth.getSampledImageView(),
                    depth.getId(), depth.format, depth.width, depth.height, VK_IMAGE_ASPECT_DEPTH_BIT),
                    colour(this.motion), colour(this.output), outputLayout);
            return this.output;
        } catch (RuntimeException failure) {
            this.feature = null;
            LOGGER.warn("[chimera] dlss: upscale failed, DLSS stops and the pack image stretches to the window: {}",
                    failure.toString());
            LOGGER.debug("[chimera] dlss: upscale failure", failure);
            return source;
        }
    }

    private void prepareImages(MemoryStack stack, VkCommandBuffer command, int renderWidth, int renderHeight,
            int windowWidth, int windowHeight) {
        if (this.output == null || this.output.width != windowWidth || this.output.height != windowHeight) {
            if (this.output != null) this.output.free();
            this.output = VulkanImage.builder(windowWidth, windowHeight).setFormat(VK_FORMAT_R8G8B8A8_UNORM)
                    .setUsage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .setLinearFiltering(true).setClamp(true).createVulkanImage();
        }
        if (this.motion == null || this.motion.width != renderWidth || this.motion.height != renderHeight) {
            if (this.motion != null) this.motion.free();
            this.motion = VulkanImage.builder(renderWidth, renderHeight).setFormat(VK_FORMAT_R16G16_SFLOAT)
                    .setUsage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT).createVulkanImage();
            // milestone 2's DLSS sees no motion
            this.motion.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdClearColorImage(command, this.motion.getId(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VkClearColorValue.calloc(stack), VkImageSubresourceRange.calloc(stack)
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1));
            this.motion.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
    }

    private static DlssFeature.Image colour(VulkanImage image) {
        return new DlssFeature.Image(image.getImageView(), image.getId(), image.format, image.width, image.height,
                VK_IMAGE_ASPECT_COLOR_BIT);
    }

    /** Frees the images once no frame uses them; the next upscale makes them again. */
    void cleanUp() {
        if (this.output != null) this.output.free();
        if (this.motion != null) this.motion.free();
        this.output = null;
        this.motion = null;
    }
}
