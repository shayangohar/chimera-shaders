// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.PackUniformProvider;
import net.chimera.shaderpack.DlssSplitPlan;
import net.chimera.shaderpack.PackFrameSchedulePlan;
import net.chimera.shaderpack.PackTargetGraphPlan;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import net.vulkanmod.vulkan.framebuffer.RenderPass;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_DONT_CARE;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_STORE_OP_DONT_CARE;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_STORE_OP_STORE;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;

/**
 * The post passes after a pack's TAA pass, run at window size on their own targets once DLSS has upscaled that
 * pass's colour. The targets they read from the passes before are scaled up at the split; those the passes before
 * read next frame are scaled back down after final.
 */
final class PackPostTail {
    private final ChimeraMainPass pass;
    final PackPostTargets targets = new PackPostTargets();
    private DlssSplitPlan plan;
    /** The split stage's first output, the colour DLSS upscales. */
    private int colour;
    /** Whether the tail reads or writes colortex0, which a final that can't run then shows. */
    private boolean showsColortex0;
    private int width;
    private int height;
    /** colortex0's stand-in, as the world's image is for the passes before the split. */
    private VulkanImage hdr;
    private final Map<String, VulkanImage> depth = new HashMap<>();
    private Framebuffer finalFramebuffer;
    private RenderPass finalRenderPass;
    private boolean ran;

    PackPostTail(ChimeraMainPass pass) {
        this.pass = pass;
    }

    /** Installs the tail at {@code width} x {@code height}; false, holding nothing, when its targets can't be made. */
    boolean configure(DlssSplitPlan plan, PackTargetGraphPlan graph, int width, int height) {
        cleanUp();
        try {
            if (!this.targets.configure(graph, Map.of())) {
                cleanUp();
                return false;
            }
            this.hdr = VulkanImage.builder(width, height).setFormat(graph.target(0).format())
                    .setUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                            | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .setLinearFiltering(true).setClamp(true).createVulkanImage();
            this.finalFramebuffer = MainPassTargets.framebuffer(width, height, 37);
            RenderPass.Builder builder = RenderPass.builder(this.finalFramebuffer);
            builder.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_DONT_CARE, VK_ATTACHMENT_STORE_OP_STORE);
            builder.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_DONT_CARE,
                    VK_ATTACHMENT_STORE_OP_DONT_CARE);
            this.finalRenderPass = builder.build();
        } catch (RuntimeException failure) {
            cleanUp();
            throw failure;
        }
        this.plan = plan;
        this.colour = plan.colour();
        this.showsColortex0 = plan.seeds().contains(0)
                || graph.steps().stream().anyMatch(step -> step.outputTargets().contains(0));
        this.width = width;
        this.height = height;
        return true;
    }

    boolean active() {
        return this.plan != null;
    }

    String stage() {
        return this.plan == null ? null : this.plan.stage();
    }

    /** Whether the tail runs right after {@code stage}. */
    boolean runsAfter(String stage) {
        return this.plan != null && this.plan.stage().equals(stage);
    }

    /** Whether {@code stage} runs in the tail rather than before the split. */
    boolean holds(String stage) {
        return this.plan != null && this.plan.tail().contains(stage);
    }

    /** At the split: DLSS and the scaled copies, then the tail's passes up to final at window size. */
    void run(VkCommandBuffer command, PackPostChain chain, float[] colortex0Clear) {
        VulkanImage source = pass.packPostTargets.activeTarget(this.colour);
        // a skipped TAA pass leaves nothing to upscale; final then resolves as without the tail
        if (source == null) return;
        Renderer.getInstance().endRenderPass(command);
        this.targets.beginFrame(command, this.hdr, colortex0Clear);
        try {
            this.targets.openPostWindow(command, PackFrameSchedulePlan.PostWindow.LATE);
            seedAll(command, source, colortex0Clear);
            serve(true);
            try {
                for (PackPostChain.PackPostExecution stage : pass.session.packPostExecution) {
                    if (holds(stage.name()) && !stage.finalStage()) {
                        chain.runTailStage(command, this.targets, this.hdr, stage);
                    }
                }
                this.targets.enterFinal(command);
            } finally {
                serve(false);
            }
        } catch (RuntimeException failure) {
            this.targets.abort(command);
            throw failure;
        }
        this.ran = true;
    }

    /** DLSS into the colour target, the other seeds and depth scaled up, and colortex0 cleared where it isn't one. */
    private void seedAll(VkCommandBuffer command, VulkanImage source, float[] colortex0Clear) {
        VulkanImage upscaled = pass.upscale.upscaleTarget(command, source);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (!this.plan.seeds().contains(0) && colortex0Clear != null && this.targets.graph().target(0).clear()) {
                PackTargetImages.clearImage(stack, command, this.hdr, colortex0Clear);
            }
            seed(stack, command, upscaled, this.targets.activeTarget(this.colour));
            for (int target : this.plan.seeds()) {
                if (target != this.colour) {
                    seed(stack, command, pass.packPostTargets.activeTarget(target), this.targets.activeTarget(target));
                }
            }
            for (String name : this.plan.depthSeeds()) seedDepth(stack, command, name);
        }
    }

    /**
     * Draws final at window size, or takes the tail's colortex0 without one, and hands the carried targets back
     * down; null when the tail didn't run this frame.
     */
    VulkanImage finish(VkCommandBuffer command, PackPostChain chain) {
        if (!this.ran) return null;
        this.ran = false;
        VulkanImage image;
        try {
            serve(true);
            try {
                image = chain.runTailFinal(command, this.targets, this.finalFramebuffer, this.finalRenderPass);
            } finally {
                serve(false);
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                for (int target : this.plan.carried()) {
                    seed(stack, command, this.targets.activeTarget(target),
                            pass.packPostTargets.activeTarget(target));
                }
            }
            pass.packPostTargets.mipsStale();
        } catch (RuntimeException failure) {
            this.targets.abort(command);
            throw failure;
        }
        this.targets.commitFrame();
        return image != null ? image : shown();
    }

    /** What the output shows when final can't run: colortex0 where the tail keeps it, else DLSS's colour. */
    VulkanImage shown() {
        return this.targets.activeTarget(this.showsColortex0 ? 0 : this.colour);
    }

    /** Window size and the scaled depth for the tail's draws, or the frame's own again. */
    private void serve(boolean tail) {
        if (tail) {
            PackUniformProvider.serveViewSize(this.width, this.height);
        } else {
            PackUniformProvider.restoreViewSize();
        }
        pass.images.serveDepth(tail ? this.depth : null);
    }

    private static void seed(MemoryStack stack, VkCommandBuffer command, VulkanImage from, VulkanImage to) {
        if (from != null && to != null && from != to) PackTargetImages.blit(stack, command, from, to);
    }

    /** A window-size copy of a depth snapshot; the live depth attachment has no colour copy to scale. */
    private void seedDepth(MemoryStack stack, VkCommandBuffer command, String name) {
        VulkanImage from = pass.packDepthTargets.image(name);
        if (from == null) from = pass.packDepthTargets.sampledImage(name);
        if (from == null) return;
        VulkanImage to = this.depth.get(name);
        if (to == null || to.format != from.format) {
            if (to != null) to.free();
            to = VulkanImage.builder(this.width, this.height).setFormat(from.format)
                    .setUsage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .setLinearFiltering(false).setClamp(true).createVulkanImage();
            this.depth.put(name, to);
        }
        PackTargetImages.blit(stack, command, from, to, true);
    }

    void cleanUp() {
        this.targets.cleanUp();
        if (this.hdr != null) this.hdr.free();
        this.hdr = null;
        this.depth.values().forEach(VulkanImage::free);
        this.depth.clear();
        if (this.finalFramebuffer != null) this.finalFramebuffer.cleanUp();
        this.finalFramebuffer = null;
        if (this.finalRenderPass != null) this.finalRenderPass.cleanUp();
        this.finalRenderPass = null;
        this.plan = null;
        this.ran = false;
    }
}
