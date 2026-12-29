// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.framegen.FrameGeneration;
import net.chimera.mixin.ChimeraRenderPassAccessor;
import net.chimera.render.shader.PackGeometryContext;
import net.chimera.shaderpack.PackConfig;
import net.chimera.upscale.Upscale;
import net.chimera.upscale.Upscaler;
import net.vulkanmod.gl.GlTexture;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import net.vulkanmod.vulkan.framebuffer.MainDepthSnapshot;
import net.vulkanmod.vulkan.framebuffer.RenderPass;
import net.vulkanmod.vulkan.framebuffer.SwapChain;
import net.vulkanmod.vulkan.texture.VulkanImage;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;

import static org.lwjgl.vulkan.VK10.*;

/**
 * The main pass's render targets and the OpenGL texture names the host reads them through. The world
 * attachments are recreated on every screen change; the output resources survive one.
 */
final class MainPassTargets {
    private final ChimeraMainPass pass;

    Framebuffer hdrFramebuffer;
    RenderPass hdrRenderPass;
    RenderPass hdrAuxRenderPass;
    RenderPass hdrAuxClearDepthRenderPass;
    Framebuffer compositeFramebuffer;
    RenderPass compositeRenderPass;
    Framebuffer packFinalFramebuffer;
    RenderPass packFinalRenderPass;
    RenderPass compositeAuxRenderPass;
    RenderPass compositeAuxClearDepthRenderPass;
    RenderPass presentRenderPass;
    /** The composite passes' counterparts over the swapchain, for a frame whose final draws straight onto it. */
    RenderPass screenRenderPass;
    RenderPass screenAuxRenderPass;
    RenderPass screenAuxClearDepthRenderPass;
    // OpenGL names aliasing the HDR world images, 0 when none
    int hdrColorGlId;
    int hdrDepthGlId;
    // OpenGL names aliasing the output images, 0 when none
    int compositeColorGlId;
    int compositeDepthGlId;

    /** The world attachments are live; they retire apart from the output. */
    boolean worldResourcesReady;

    /** The output target, which outlives screen changes, and its aliases are live. */
    boolean outputResourcesReady;

    /** A screen opened or closed: the world attachments are recreated at the next frame boundary. */
    boolean worldRefreshDue;

    /** The swapchain format the present render pass was built for. */
    private int presentFormat;

    /** The pack's render size; null without targets. */
    private PackRenderSize renderSize;

    /** How the pack is upscaled; null when it isn't. */
    private Upscale upscale;
    /** Whether the targets were built with the effects after the pack's TAA at window size. */
    private boolean postAtWindowSize;

    MainPassTargets(ChimeraMainPass pass) {
        this.pass = pass;
    }

    /**
     * Recreates the world attachments a screen change retired, before the frame records. Not a VulkanMod frame
     * op: a framebuffer retired while those run would be destroyed at once, while the previous frame may use it.
     */
    void refreshWorldResourcesIfDue() {
        if (!this.worldRefreshDue) return;
        this.worldRefreshDue = false;
        refreshWorldResources();
    }

    void createResources() {
        pass.session.packPostChainActive = false;
        pass.packPostTargets.cleanUp();
        pass.postTail.cleanUp();
        pass.packDepthTargets.cleanUp();
        pass.depthLayers().cleanUp();
        cleanUpFramebuffersAndPasses();
        pass.cleanUpPipelines();

        SwapChain swapChain = Vulkan.getSwapChain();
        int width = Math.max(swapChain.getWidth(), 1);
        int height = Math.max(swapChain.getHeight(), 1);
        this.presentFormat = swapChain.getFormat();
        this.upscale = Upscaler.upscale(width, height);
        this.postAtWindowSize = Upscaler.postAtWindowSize();
        this.renderSize = this.upscale == null ? new PackRenderSize(width, height)
                : new PackRenderSize(this.upscale.width(), this.upscale.height());
        if (this.upscale != null) {
            ChimeraMainPass.LOGGER.debug("[chimera] {} {} renders {}x{} for {}x{}", Upscaler.name(),
                    this.upscale.quality(), this.upscale.width(), this.upscale.height(), width, height);
        }

        pass.sessions.loadPackConfig();
        PackConfig.ShadowSettings shadowSettings = pass.packConfig != null
                ? pass.packConfig.shadowSettings()
                : new PackConfig.ShadowSettings(
                        PackConfig.DEFAULT_SHADOW_MAP_RESOLUTION,
                        PackConfig.DEFAULT_SHADOW_DISTANCE,
                        Map.of(), List.of());
        pass.shadowPass.shadowMap.init(shadowSettings,
                pass.packPassComputes == null ? Map.of() : pass.packPassComputes.shadowTargets());
        createHdrFramebuffer(this.renderSize.width(), this.renderSize.height());
        createOutputFramebuffer(width, height, this.renderSize);
        createRenderPasses();
        pass.createPipelines();
        createHdrInteropTextures();
        createOutputInteropTextures();
        this.worldResourcesReady = true;
        this.outputResourcesReady = true;
        pass.currentFramebuffer = this.compositeFramebuffer;
        pass.earlyOutputPass = true;
        pass.postChain.configurePackPostTargets(this.renderSize.width(), this.renderSize.height());
        pass.load.loadPackPipelines();
        if (pass.shadowPass.usePackShadowRuntime() && pass.shadowPass.shadowMap.isInitialized()) {
            pass.shadowPass.packShadowDepth.install();
        }
    }

    /**
     * Whether the live resources still serve the swapchain VulkanMod just recreated. A minimise recreates it at
     * 0x0, which Iris ignores; rebuilding the pack's targets then would wipe their history.
     */
    boolean serveSwapchain() {
        Framebuffer output = this.compositeFramebuffer;
        if (!this.outputResourcesReady || output == null || !outputResourcesLive()) {
            return false;
        }
        SwapChain swapChain = Vulkan.getSwapChain();
        // the effects after the pack's TAA move to window size and back with new targets
        return serves(output.getWidth(), output.getHeight(), this.presentFormat, this.upscale,
                swapChain.getWidth(), swapChain.getHeight(), swapChain.getFormat(), Upscaler::upscale)
                && this.postAtWindowSize == Upscaler.postAtWindowSize();
    }

    /** Whether targets built at one size, format and upscale serve the swapchain; a 0x0 one draws nothing. */
    static boolean serves(int builtWidth, int builtHeight, int builtFormat, Upscale builtUpscale, int width,
            int height, int format, BiFunction<Integer, Integer, Upscale> upscale) {
        if (width == 0 && height == 0) return true;
        return builtWidth == width && builtHeight == height && builtFormat == format
                && Objects.equals(builtUpscale, upscale.apply(width, height));
    }

    void invalidateWorldResources() {
        long oldHdrId = hdrImageId();
        Framebuffer oldHdr = this.hdrFramebuffer;
        this.worldResourcesReady = false;
        pass.levelPhase = false;
        pass.pendingDepthClear = false;
        pass.shadowPass.shadowPending = false;
        if (oldHdr == null && this.hdrColorGlId == 0 && this.hdrDepthGlId == 0) {
            return;
        }

        // an open pack geometry window borrows the HDR depth attachment; close it before retiring the
        // framebuffer, so no later RenderPass reaches the old depth image
        if (PackGeometryContext.active()) {
            Renderer.getInstance().endRenderPass();
            PackGeometryContext.close();
        }
        if (ChimeraMainPass.boundFramebuffer() == oldHdr) {
            Renderer.getInstance().endRenderPass();
        }
        releaseHdrInteropTextures();
        if (oldHdr != null) oldHdr.cleanUp();
        this.hdrFramebuffer = null;
        if (pass.currentFramebuffer == oldHdr) {
            pass.currentFramebuffer = this.compositeFramebuffer;
        }
        if (ChimeraMainPass.TRACE_TRANSITIONS) {
            ChimeraMainPass.LOGGER.info(
                    "[chimera] invalidated world attachments at frame boundary frame={} oldHdrId={}",
                    Renderer.getCurrentFrame(), oldHdrId);
        }
    }

    /**
     * Retires and recreates the HDR attachments at a frame boundary. hdrFramebuffer must not stay null, since
     * openLevelSegment can run before another recreate boundary.
     */
    void refreshWorldResources() {
        invalidateWorldResources();
        recreateWorldAttachments();
        if (ChimeraMainPass.TRACE_TRANSITIONS) {
            ChimeraMainPass.LOGGER.info("[chimera] recreated world attachments at frame boundary frame={} newHdrId={}",
                    Renderer.getCurrentFrame(), hdrImageId());
        }
    }

    void recreateWorldAttachments() {
        PackRenderSize size = renderSize();
        createHdrFramebuffer(size.width(), size.height());
        createHdrInteropTextures();
        pass.depth.hdrDepthReadable = false;
        this.worldResourcesReady = true;
        pass.earlyOutputPass = false;
    }

    void ensureWorldResources() {
        if (this.worldResourcesReady && hdrResourcesLive()) {
            return;
        }

        invalidateWorldResources();
        recreateWorldAttachments();
        if (ChimeraMainPass.TRACE_TRANSITIONS) {
            ChimeraMainPass.LOGGER.info("[chimera] recreated world attachments before level frame={} newHdrId={}",
                    Renderer.getCurrentFrame(), hdrImageId());
        }
    }

    void ensureOutputResources() {
        if (this.outputResourcesReady && outputResourcesLive()) {
            return;
        }
        ChimeraMainPass.LOGGER.warn("[chimera] stable output attachment closed; rebuilding full pass resources");
        createResources();
    }

    /**
     * Creates the HDR framebuffer and repoints the HDR render passes at it, since a Reforged RenderPass
     * transitions its framebuffer's images; repointing keeps the pipeline variants Reforged caches per pass.
     */
    void createHdrFramebuffer(int width, int height) {
        this.hdrFramebuffer = framebuffer(width, height, pass.packHdrFormat);
        for (RenderPass hdrPass : new RenderPass[] {hdrRenderPass, hdrAuxRenderPass, hdrAuxClearDepthRenderPass}) {
            if (hdrPass != null) ((ChimeraRenderPassAccessor) hdrPass).chimera$setFramebuffer(this.hdrFramebuffer);
        }
    }

    /**
     * The pass the world target opens with: clearing both, or loading colour when the HDR image carries
     * colortex0 from the last frame.
     */
    RenderPass worldOpenPass() {
        return pass.packPostTargets.carriesColortex0() ? hdrAuxClearDepthRenderPass : hdrRenderPass;
    }

    /**
     * The pass that resumes {@code bound} after Reforged splits it for a readback or blit: a clearing world or
     * output pass resumes with its load twin, so what was drawn stays.
     */
    RenderPass resumePass(RenderPass bound) {
        if (bound == hdrRenderPass || bound == hdrAuxClearDepthRenderPass) return hdrAuxRenderPass;
        if (bound == compositeRenderPass || bound == compositeAuxClearDepthRenderPass) return compositeAuxRenderPass;
        if (bound == screenRenderPass || bound == screenAuxClearDepthRenderPass) return screenAuxRenderPass;
        return bound;
    }

    void createOutputFramebuffer(int width, int height, PackRenderSize render) {
        // VK_FORMAT_R8G8B8A8_UNORM; under Streamline a kernel may zero its alpha for the interface mask, and turning
        // Frame Generation on keeps these targets (serveSwapchain)
        this.compositeFramebuffer = framebuffer(width, height, 37,
                FrameGeneration.takesMask() ? VK_IMAGE_USAGE_STORAGE_BIT : 0);
        // pack final renders here at the pack's size, in GL row order, with the output's formats
        this.packFinalFramebuffer = framebuffer(render.width(), render.height(), 37);
    }

    /** The pack's render size; the swapchain's without targets. */
    PackRenderSize renderSize() {
        if (this.renderSize != null) return this.renderSize;
        SwapChain swapChain = Vulkan.getSwapChain();
        return new PackRenderSize(swapChain.getWidth(), swapChain.getHeight());
    }

    /** How these targets are upscaled; null when they aren't. */
    Upscale upscale() {
        return this.upscale;
    }

    /** Whether {@code framebuffer} is the world target, rendering smaller than the output. */
    boolean rendersBelowOutput(Framebuffer framebuffer) {
        Framebuffer output = this.compositeFramebuffer;
        return framebuffer != null && framebuffer == this.hdrFramebuffer && output != null
                && (framebuffer.getWidth() != output.getWidth() || framebuffer.getHeight() != output.getHeight());
    }

    /**
     * A framebuffer as Reforged's builder makes one, with transfer usage on its colour image, which the post
     * chain and screenshots copy.
     */
    static Framebuffer framebuffer(int width, int height, int colorFormat) {
        return framebuffer(width, height, colorFormat, 0);
    }

    /** With {@code moreUsage} beyond a drawn, sampled and copied colour image's. */
    static Framebuffer framebuffer(int width, int height, int colorFormat, int moreUsage) {
        VulkanImage color = VulkanImage.builder(width, height)
                .setFormat(colorFormat)
                .setUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                        | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | moreUsage)
                .setLinearFiltering(true).setClamp(true).createVulkanImage();
        VulkanImage depth = VulkanImage.createDepthImage(Vulkan.getDefaultDepthFormat(), width, height,
                MainDepthSnapshot.depthAttachmentUsage(), false, true);
        return Framebuffer.builder(color, depth).build();
    }

    void createRenderPasses() {
        // world depth is always stored: the world pass is suspended mid-frame (shadow segment, family windows)
        // and resumes with a depth load, so a DONT_CARE store would leave later layers testing discarded depth
        RenderPass.Builder b = RenderPass.builder(this.hdrFramebuffer);
        b.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_STORE);
        b.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_STORE);
        this.hdrRenderPass = b.build();

        b = RenderPass.builder(this.hdrFramebuffer);
        b.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_LOAD, VK_ATTACHMENT_STORE_OP_STORE);
        b.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_LOAD, VK_ATTACHMENT_STORE_OP_STORE);
        b.getColorAttachmentInfo().setFinalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        this.hdrAuxRenderPass = b.build();

        b = RenderPass.builder(this.hdrFramebuffer);
        b.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_LOAD, VK_ATTACHMENT_STORE_OP_STORE);
        b.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_STORE);
        b.getColorAttachmentInfo().setFinalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        this.hdrAuxClearDepthRenderPass = b.build();
        // the world keeps GL row order for pack screen-space math
        ChimeraRasterOrientation.markGlOriented(this.hdrRenderPass);
        ChimeraRasterOrientation.markGlOriented(this.hdrAuxRenderPass);
        ChimeraRasterOrientation.markGlOriented(this.hdrAuxClearDepthRenderPass);

        // output depth is stored too: the hand and the GUI split the output pass, each resuming with a depth load;
        // NVIDIA happens to keep DONT_CARE depth, other drivers need not
        b = RenderPass.builder(this.compositeFramebuffer);
        b.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_STORE);
        b.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_STORE);
        this.compositeRenderPass = b.build();

        b = RenderPass.builder(this.compositeFramebuffer);
        b.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_LOAD, VK_ATTACHMENT_STORE_OP_STORE);
        b.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_LOAD, VK_ATTACHMENT_STORE_OP_STORE);
        b.getColorAttachmentInfo().setFinalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        this.compositeAuxRenderPass = b.build();

        b = RenderPass.builder(this.compositeFramebuffer);
        b.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_LOAD, VK_ATTACHMENT_STORE_OP_STORE);
        b.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_STORE);
        b.getColorAttachmentInfo().setFinalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        this.compositeAuxClearDepthRenderPass = b.build();

        b = RenderPass.builder(this.packFinalFramebuffer);
        b.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_DONT_CARE, VK_ATTACHMENT_STORE_OP_STORE);
        b.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_DONT_CARE, VK_ATTACHMENT_STORE_OP_DONT_CARE);
        this.packFinalRenderPass = b.build();

        b = RenderPass.builder(Vulkan.getSwapChain());
        b.getColorAttachmentInfo().setFinalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        b.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_STORE);
        b.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_DONT_CARE, VK_ATTACHMENT_STORE_OP_DONT_CARE);
        this.presentRenderPass = b.build();
        createScreenRenderPasses();
    }

    /** The output passes again over the swapchain and its depth, which the hand and the GUI split and resume. */
    private void createScreenRenderPasses() {
        // final's flip covers the whole image, so its old contents are neither loaded nor cleared
        RenderPass.Builder b = RenderPass.builder(Vulkan.getSwapChain());
        b.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_DONT_CARE, VK_ATTACHMENT_STORE_OP_STORE);
        b.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_STORE);
        b.getColorAttachmentInfo().setFinalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        this.screenRenderPass = b.build();

        b = RenderPass.builder(Vulkan.getSwapChain());
        b.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_LOAD, VK_ATTACHMENT_STORE_OP_STORE);
        b.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_LOAD, VK_ATTACHMENT_STORE_OP_STORE);
        b.getColorAttachmentInfo().setFinalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        this.screenAuxRenderPass = b.build();

        b = RenderPass.builder(Vulkan.getSwapChain());
        b.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_LOAD, VK_ATTACHMENT_STORE_OP_STORE);
        b.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_CLEAR, VK_ATTACHMENT_STORE_OP_STORE);
        b.getColorAttachmentInfo().setFinalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        this.screenAuxClearDepthRenderPass = b.build();
    }

    void createHdrInteropTextures() {
        this.hdrColorGlId = createGlAlias(this.hdrFramebuffer.getColorAttachment());
        this.hdrDepthGlId = createGlAlias(this.hdrFramebuffer.getDepthAttachment());
    }

    void createOutputInteropTextures() {
        this.compositeColorGlId = createGlAlias(this.compositeFramebuffer.getColorAttachment());
        this.compositeDepthGlId = createGlAlias(this.compositeFramebuffer.getDepthAttachment());
    }

    boolean hdrResourcesLive() {
        return live(this.hdrFramebuffer, this.hdrColorGlId, this.hdrDepthGlId);
    }

    boolean outputResourcesLive() {
        return live(this.compositeFramebuffer, this.compositeColorGlId, this.compositeDepthGlId);
    }

    long hdrImageId() {
        return this.hdrFramebuffer == null ? 0L : this.hdrFramebuffer.getColorAttachment().getId();
    }

    void releaseHdrInteropTextures() {
        retireGlAlias(this.hdrColorGlId);
        retireGlAlias(this.hdrDepthGlId);
        this.hdrColorGlId = 0;
        this.hdrDepthGlId = 0;
    }

    void releaseOutputInteropTextures() {
        retireGlAlias(this.compositeColorGlId);
        retireGlAlias(this.compositeDepthGlId);
        this.compositeColorGlId = 0;
        this.compositeDepthGlId = 0;
    }

    void cleanUpFramebuffersAndPasses() {
        this.worldResourcesReady = false;
        this.outputResourcesReady = false;
        pass.depth.hdrDepthReadable = false;
        releaseHdrInteropTextures();
        releaseOutputInteropTextures();
        if (this.hdrFramebuffer != null) this.hdrFramebuffer.cleanUp();
        if (this.compositeFramebuffer != null) this.compositeFramebuffer.cleanUp();
        if (this.packFinalFramebuffer != null) this.packFinalFramebuffer.cleanUp();
        pass.lods().cleanUp();
        pass.upscale.cleanUp();
        pass.frameFeed.cleanUp();
        ChimeraRasterOrientation.unmark(this.hdrRenderPass);
        ChimeraRasterOrientation.unmark(this.hdrAuxRenderPass);
        ChimeraRasterOrientation.unmark(this.hdrAuxClearDepthRenderPass);
        if (this.hdrRenderPass != null) this.hdrRenderPass.cleanUp();
        if (this.hdrAuxRenderPass != null) this.hdrAuxRenderPass.cleanUp();
        if (this.hdrAuxClearDepthRenderPass != null) this.hdrAuxClearDepthRenderPass.cleanUp();
        if (this.compositeRenderPass != null) this.compositeRenderPass.cleanUp();
        if (this.packFinalRenderPass != null) this.packFinalRenderPass.cleanUp();
        if (this.compositeAuxRenderPass != null) this.compositeAuxRenderPass.cleanUp();
        if (this.compositeAuxClearDepthRenderPass != null) this.compositeAuxClearDepthRenderPass.cleanUp();
        if (this.presentRenderPass != null) this.presentRenderPass.cleanUp();
        if (this.screenRenderPass != null) this.screenRenderPass.cleanUp();
        if (this.screenAuxRenderPass != null) this.screenAuxRenderPass.cleanUp();
        if (this.screenAuxClearDepthRenderPass != null) this.screenAuxClearDepthRenderPass.cleanUp();
        this.hdrFramebuffer = null;
        this.compositeFramebuffer = null;
        this.packFinalFramebuffer = null;
        this.renderSize = null;
        this.upscale = null;
        pass.currentFramebuffer = null;
        this.hdrRenderPass = null;
        this.hdrAuxRenderPass = null;
        this.hdrAuxClearDepthRenderPass = null;
        this.compositeRenderPass = null;
        this.packFinalRenderPass = null;
        this.compositeAuxRenderPass = null;
        this.compositeAuxClearDepthRenderPass = null;
        this.presentRenderPass = null;
        this.screenRenderPass = null;
        this.screenAuxRenderPass = null;
        this.screenAuxClearDepthRenderPass = null;
    }

    private static boolean live(Framebuffer framebuffer, int colorGlId, int depthGlId) {
        return framebuffer != null && colorGlId != 0 && depthGlId != 0
                && framebuffer.getColorAttachment().getId() != 0L
                && framebuffer.getDepthAttachment().getId() != 0L;
    }

    // OpenGL names for Chimera's images, since VulkanMod binds sampled images from GL texture units

    private static int createGlAlias(VulkanImage image) {
        int id = GlTexture.genTextureId();
        GlTexture.bindIdToImage(id, image);
        return id;
    }

    /** Deletes an alias name without freeing its image, which its owner frees. */
    private static void retireGlAlias(int id) {
        if (id == 0 || GlTexture.getTexture(id) == null) return;
        GlTexture.setVulkanImage(id, null);
        GlTexture.glDeleteTextures(id);
    }
}
