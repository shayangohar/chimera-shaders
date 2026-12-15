// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.ChimeraPostPipelines;
import net.chimera.render.shader.MrtPipelineContext;
import net.chimera.render.shader.PackGeometryContext;
import net.chimera.shaderpack.DepthGraphPlan;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkViewport;

import java.util.Arrays;

import static org.lwjgl.vulkan.KHRDynamicRendering.VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO_KHR;
import static org.lwjgl.vulkan.KHRDynamicRendering.VK_STRUCTURE_TYPE_RENDERING_INFO_KHR;
import static org.lwjgl.vulkan.KHRDynamicRendering.vkCmdBeginRenderingKHR;
import static org.lwjgl.vulkan.KHRDynamicRendering.vkCmdEndRenderingKHR;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_CLEAR;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_STORE_OP_STORE;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdDraw;
import static org.lwjgl.vulkan.VK10.vkCmdSetViewport;

/**
 * Owns the pack's depthtex0/1/2 snapshots, converted from the world depth into colour images, for one variant.
 * After the level, depthtex0 can be the world depth itself.
 */
public final class PackDepthTargets {
    private static final String[] TIMER_NAMES = {"depthtex0", "depthtex1", "depthtex2"};
    private final VulkanImage[] images = new VulkanImage[3];
    private final boolean[] valid = new boolean[3];
    private final boolean[] previousValid = new boolean[3];
    /** Images holding a capture, or the far plane before the first: a draw may sample them. */
    private final boolean[] defined = new boolean[3];
    private DepthGraphPlan plan = DepthGraphPlan.empty();
    private GraphicsPipeline conversionPipeline;
    private final DepthSampleView depthSampleView = new DepthSampleView();
    private boolean configured;
    /** depthtex0 after the level: the world depth itself, until the next frame; null otherwise. */
    private VulkanImage liveScene;
    /** The world depth whose depth-only view every sampled binding of it uses. */
    private VulkanImage registeredDepth;

    public boolean configure(int width, int height, DepthGraphPlan plan) {
        cleanUp();
        this.plan = plan == null ? DepthGraphPlan.empty() : plan;
        if (!this.plan.any()) return false;
        Arrays.fill(this.valid, false);
        Arrays.fill(this.previousValid, false);
        Arrays.fill(this.defined, false);
        MrtPipelineContext.begin(new int[] {this.plan.format()}, 1);
        try {
            this.conversionPipeline = ChimeraPostPipelines.createDepthPipeline();
        } finally {
            MrtPipelineContext.end();
        }
        for (int index = 0; index < images.length; index++) {
            if (!required(index)) continue;
            this.images[index] = VulkanImage.builder(Math.max(1, width), Math.max(1, height))
                    .setFormat(this.plan.format())
                    // DLSS's window-size passes take a scaled copy
                    .setUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                            | VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
                    // point-sampled, as Iris's depthtex0/1/2 are
                    .setLinearFiltering(false)
                    .setClamp(true)
                    .createVulkanImage();
        }
        this.configured = this.conversionPipeline != null;
        return this.configured;
    }

    public boolean captureScene(VkCommandBuffer commandBuffer, VulkanImage rawDepth) {
        if (!this.configured || rawDepth == null) return false;
        return !required(0) || convert(commandBuffer, rawDepth, 0, false);
    }

    /**
     * Serves depthtex0 from the readable world depth itself, through its depth-only view, as Iris samples its live
     * depth texture; false when depthtex0 isn't read or has no view.
     */
    public boolean serveLiveScene(VulkanImage rawDepth) {
        if (!this.configured || rawDepth == null || !required(0)) return false;
        long view = this.depthSampleView.ensure(rawDepth);
        if (view == 0L) return false;
        if (this.registeredDepth != rawDepth) ChimeraDepthViewOverride.unregisterOwned(this.registeredDepth);
        ChimeraDepthViewOverride.registerOwned(rawDepth, view);
        this.registeredDepth = rawDepth;
        this.liveScene = rawDepth;
        return true;
    }

    /** Captures depthtex0 mid-world and gives the depth back to the world pass; the level-end capture replaces it. */
    public boolean captureDrawnScene(VkCommandBuffer commandBuffer, VulkanImage rawDepth) {
        return configured && rawDepth != null && required(0)
                && convert(commandBuffer, rawDepth, 0, true);
    }

    /** Captures depthtex1, the opaque depth before translucents, and gives the depth back to the world pass. */
    public boolean captureOpaque(VkCommandBuffer commandBuffer, VulkanImage rawDepth) {
        return configured && rawDepth != null && required(1)
                && convert(commandBuffer, rawDepth, 1, true);
    }

    /** Captures depthtex2, the depth before the hand draws, and gives the depth back to the world pass. */
    public boolean capturePreHand(VkCommandBuffer commandBuffer, VulkanImage rawDepth) {
        return configured && rawDepth != null && required(2)
                && convert(commandBuffer, rawDepth, 2, true);
    }

    /** Starts a world frame; a never-captured target is cleared to the far plane so it reads defined depth. */
    public void beginFrame(VkCommandBuffer commandBuffer) {
        this.liveScene = null;
        System.arraycopy(this.valid, 0, this.previousValid, 0, this.valid.length);
        Arrays.fill(this.valid, false);
        for (int index = 0; index < images.length; index++) {
            if (images[index] != null && !defined[index]) clearToFarPlane(commandBuffer, index);
        }
    }

    private void clearToFarPlane(VkCommandBuffer commandBuffer, int index) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            images[index].transitionImageLayout(stack, commandBuffer, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            vkCmdBeginRenderingKHR(commandBuffer, snapshotRendering(stack, images[index], 1.0f));
            vkCmdEndRenderingKHR(commandBuffer);
            images[index].transitionImageLayout(stack, commandBuffer, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
        defined[index] = true;
    }

    /** Publishes the captures made during the current world frame. */
    public void commitFrame() {
        System.arraycopy(this.valid, 0, this.previousValid, 0, this.valid.length);
    }

    private boolean convert(VkCommandBuffer commandBuffer, VulkanImage rawDepth, int index, boolean restore) {
        GpuTimer.push(TIMER_NAMES[index]);
        try {
            return recordConversion(commandBuffer, rawDepth, index, restore);
        } finally {
            GpuTimer.pop(TIMER_NAMES[index]);
        }
    }

    private boolean recordConversion(
            VkCommandBuffer commandBuffer,
            VulkanImage rawDepth,
            int index,
            boolean restoreDepthAttachment
    ) {
        Renderer renderer = Renderer.getInstance();
        if (!canRecordConversion(commandBuffer, rawDepth, index)) {
            return false;
        }
        VulkanImage previousDepthBinding = VTextureSelector.getImage(6);
        // the copy must overwrite; an inherited blend such as a glint's would square every captured depth
        HostPipelineState previousState = HostPipelineState.capture();
        HostPipelineState.prepareFullscreen();
        boolean renderingActive = false;
        boolean depthReadLayoutActive = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (renderer.getBoundRenderPass() != null) {
                renderer.endRenderPass(commandBuffer);
            }
            long depthView = this.depthSampleView.ensure(rawDepth);
            if (depthView == 0L) {
                return false;
            }
            rawDepth.transitionImageLayout(stack, commandBuffer, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            depthReadLayoutActive = true;
            images[index].transitionImageLayout(stack, commandBuffer,
                    VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            ChimeraDepthViewOverride.bind(rawDepth, depthView);
            VTextureSelector.bindTexture(6, rawDepth);
            vkCmdBeginRenderingKHR(commandBuffer, snapshotRendering(stack, images[index], 0.0f));
            renderer.setBoundRenderPass(ChimeraRenderingPass.of(new int[] {images[index].format}, 0, false));
            renderingActive = true;
            // set directly: Reforged keeps the game's viewport box, which a later main-target bind restores
            vkCmdSetViewport(commandBuffer, 0, VkViewport.malloc(1, stack).x(0).y(images[index].height)
                    .width(images[index].width).height(-images[index].height).minDepth(0).maxDepth(1));
            renderer.bindGraphicsPipeline(this.conversionPipeline);
            renderer.uploadAndBindUBOs(this.conversionPipeline);
            vkCmdDraw(commandBuffer, ChimeraPostPipelines.FULLSCREEN_VERTICES, 1, 0, 0);
            vkCmdEndRenderingKHR(commandBuffer);
            renderingActive = false;
            images[index].transitionImageLayout(stack, commandBuffer,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            if (restoreDepthAttachment) {
                rawDepth.transitionImageLayout(stack, commandBuffer,
                        VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
                depthReadLayoutActive = false;
            }
            valid[index] = true;
            defined[index] = true;
            renderer.setBoundRenderPass(null);
            renderer.setBoundFramebuffer(null);
            return true;
        } catch (RuntimeException failure) {
            if (renderingActive) {
                try {
                    vkCmdEndRenderingKHR(commandBuffer);
                } catch (RuntimeException ignored) {
                    // keep the original conversion failure as the outcome
                }
            }
            if (restoreDepthAttachment && depthReadLayoutActive) {
                try (MemoryStack cleanupStack = MemoryStack.stackPush()) {
                    rawDepth.transitionImageLayout(cleanupStack, commandBuffer,
                            VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
                } catch (RuntimeException ignored) {
                    // the conversion already failed; the host depth path takes over
                }
            }
            renderer.setBoundRenderPass(null);
            renderer.setBoundFramebuffer(null);
            return false;
        } finally {
            previousState.restore();
            ChimeraDepthViewOverride.clear();
            VTextureSelector.bindTexture(6, previousDepthBinding);
        }
    }

    /** A snapshot cannot record inside the pack geometry context, where the RenderPass mixin redirects rendering. */
    private boolean canRecordConversion(VkCommandBuffer commandBuffer, VulkanImage rawDepth, int index) {
        return !PackGeometryContext.active()
                && commandBuffer != null
                && commandBuffer.address() != 0L
                && rawDepth.getId() != 0L
                && images[index] != null
                && images[index].getId() != 0L
                && conversionPipeline != null;
    }

    /** Dynamic rendering that clears one snapshot image to {@code depth} over its whole extent. */
    private static VkRenderingInfo snapshotRendering(MemoryStack stack, VulkanImage snapshot, float depth) {
        VkClearValue clear = VkClearValue.calloc(stack);
        clear.color().float32(stack.floats(depth, 0.0f, 0.0f, 0.0f));
        VkRenderingAttachmentInfo.Buffer attachments = VkRenderingAttachmentInfo.calloc(1, stack);
        attachments.get(0)
                .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO_KHR)
                .imageView(snapshot.getImageView())
                .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                .clearValue(clear);
        VkRect2D area = VkRect2D.calloc(stack);
        area.offset().set(0, 0);
        area.extent().set(snapshot.width, snapshot.height);
        return VkRenderingInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_RENDERING_INFO_KHR)
                .renderArea(area)
                .layerCount(1)
                .pColorAttachments(attachments);
    }

    public VulkanImage image(String name) {
        return switch (name) {
            case "depthtex0" -> liveScene != null ? liveScene : valid[0] ? images[0] : null;
            case "depthtex1" -> valid[1] ? images[1] : null;
            case "depthtex2" -> valid[2] ? images[2] : null;
            default -> null;
        };
    }

    /**
     * The image a draw samples: this frame's capture, else the last, as Iris's depth textures persist between
     * copies. NeoForge's solid particles draw before the depthtex1 capture.
     */
    public VulkanImage sampledImage(String name) {
        int index = switch (name) {
            case "depthtex0" -> 0;
            case "depthtex1" -> 1;
            case "depthtex2" -> 2;
            default -> -1;
        };
        if (index == 0 && liveScene != null) return liveScene;
        return index >= 0 && defined[index] ? images[index] : null;
    }

    public boolean isConfigured() { return configured; }
    public DepthGraphPlan plan() { return plan; }

    public boolean currentAvailable(String name) {
        return switch (name) {
            case "depthtex0" -> valid[0] || liveScene != null;
            case "depthtex1" -> valid[1];
            case "depthtex2" -> valid[2];
            default -> false;
        };
    }

    public boolean previousAvailable(String name) {
        return switch (name) {
            case "depthtex0" -> previousValid[0];
            case "depthtex1" -> previousValid[1];
            case "depthtex2" -> previousValid[2];
            default -> false;
        };
    }

    public void cleanUp() {
        for (VulkanImage image : images) if (image != null) image.free();
        if (conversionPipeline != null) conversionPipeline.cleanUp();
        ChimeraDepthViewOverride.unregisterOwned(this.registeredDepth);
        this.registeredDepth = null;
        this.liveScene = null;
        // Chimera's own raw handle; HandleRetirement destroys it once no frame can sample it
        this.depthSampleView.destroy();
        Arrays.fill(images, null);
        Arrays.fill(valid, false);
        Arrays.fill(previousValid, false);
        Arrays.fill(defined, false);
        conversionPipeline = null;
        configured = false;
        plan = DepthGraphPlan.empty();
    }

    private boolean required(int index) {
        return switch (index) {
            case 0 -> plan.depthtex0();
            case 1 -> plan.depthtex1();
            case 2 -> plan.depthtex2();
            default -> false;
        };
    }
}
