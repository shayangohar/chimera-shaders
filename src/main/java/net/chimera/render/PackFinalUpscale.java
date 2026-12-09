// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.chimera.dlss.Dlss;
import net.chimera.dlss.DlssFeature;
import net.chimera.dlss.DlssJitter;
import net.chimera.dlss.DlssUpscale;
import net.chimera.dlss.Ngx;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.PackUniformProvider;
import net.chimera.shaderpack.GeometryOutputPlan;
import net.chimera.shaderpack.WorldJitter;
import net.minecraft.client.Minecraft;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageSubresourceRange;

import static org.lwjgl.vulkan.VK10.*;

/**
 * DLSS from the pack's last world image to the window. The DLSS feature and its images are made on first use and
 * remade when what they serve changes.
 */
final class PackFinalUpscale {
    /** What a DLSS feature is made for; a change remakes it. */
    private record Use(Dlss.Upscale upscale, Ngx.Preset model, int windowWidth, int windowHeight, int format) {}

    private final ChimeraMainPass pass;
    private DlssFeature feature;
    private Use featureUse;
    private VulkanImage motion;
    /** Things' own motion this frame, depth-tagged (CameraMotion). */
    private VulkanImage objectMotion;
    private VulkanImage output;
    private CameraMotion cameraMotion;
    /** Whether the camera motion pass was built, or failed to, this session. */
    private boolean cameraMotionBuilt;
    /** DLSS's output, sharpened. */
    private VulkanImage sharpened;
    private DlssSharpen sharpen;
    /** Whether the sharpening pass was built, or failed to build or record, this session. */
    private boolean sharpenTried;
    private final DlssHistory history = new DlssHistory();
    private final DlssJitterGate jitterGate = new DlssJitterGate();
    /** World frames begun this session. */
    private long worldFrame;
    /** This frame's jitter in render pixels, which the world's draws took; zero when DLSS won't upscale it. */
    private float jitterX;
    private float jitterY;
    private final DlssReload reload = new DlssReload();

    PackFinalUpscale(ChimeraMainPass pass) {
        this.pass = pass;
    }

    /** Picks this frame's jitter before the world draws: the next in the cycle, or none when DLSS won't run. */
    void beginFrame() {
        this.worldFrame++;
        // a pack loads for DLSS jittered with its own TAA off; once DLSS or its settings change it loads again
        DlssReload.Load wanted = DlssReload.Load.wanted();
        DlssReload.Load loaded = DlssReload.Load.loaded();
        if (this.reload.check(wanted, loaded,
                () -> ChimeraRenderer.reloadPack() != ChimeraRenderer.PackRequestResult.NOT_READY)) {
            ChimeraMod.LOGGER.info("[chimera] dlss: reloading the pack {}", wanted.jitter() == loaded.jitter()
                    ? "for DLSS's settings" : wanted.jitter() ? "for DLSS" : "with its own TAA");
        }
        Dlss.Upscale upscale = pass.targets.upscale();
        Framebuffer window = pass.targets.compositeFramebuffer;
        // the loaded pack's world programs shift only when the load took the jitter; without the motion pass DLSS
        // starts afresh each frame, and a jittered frame alone would shake
        boolean motion = !this.cameraMotionBuilt || this.cameraMotion != null;
        boolean jitters = this.jitterGate.beginFrame(upscale != null && window != null && Dlss.on()
                && WorldJitter.enabled() && motion);
        float[] offset = jitters ? DlssJitter.offset(this.worldFrame,
                DlssJitter.phases(window.getWidth(), upscale.width())) : new float[2];
        this.jitterX = offset[0];
        this.jitterY = offset[1];
        float[] clip = jitters ? DlssJitter.clipUnits(offset, upscale.width(), upscale.height()) : new float[2];
        PackUniformProvider.setClipJitter(clip[0], clip[1]);
        WorldMipBias.set(mipBias(jitters, upscale, window == null ? 0 : window.getWidth(), Dlss.mipBiasOffset()));
    }

    /**
     * The world's texture LOD bias this frame: NVIDIA's with the player's {@code offset} for a jittered frame DLSS
     * upscales, else none, since finer levels alias in a single frame and only the jittered history resolves them.
     */
    static float mipBias(boolean jitters, Dlss.Upscale upscale, int windowWidth, float offset) {
        return jitters ? WorldMipBias.of(upscale.width(), windowWidth) + offset : 0.0F;
    }

    /** Whether DLSS upscales {@code source} this frame. */
    boolean runs(VulkanImage source) {
        return runs(pass.targets.upscale(), Dlss.on(), pass.targets.compositeFramebuffer != null, source.width,
                source.height);
    }

    /** Whether DLSS takes a {@code width} x {@code height} image: it runs, and the targets were sized for that. */
    static boolean runs(Dlss.Upscale upscale, boolean dlssOn, boolean window, int width, int height) {
        return upscale != null && dlssOn && window && width == upscale.width() && height == upscale.height();
    }

    /**
     * {@code source} upscaled to the window, or {@code source} itself for the resolve to stretch when DLSS doesn't
     * run or fails. A run ends the open render pass.
     */
    VulkanImage upscale(VkCommandBuffer command, VulkanImage source) {
        if (!runs(source)) return source;
        Framebuffer window = pass.targets.compositeFramebuffer;
        Renderer.getInstance().endRenderPass(command);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            Use use = new Use(pass.targets.upscale(), Dlss.model(), window.getWidth(), window.getHeight(),
                    source.format);
            boolean newInstance = !use.equals(this.featureUse);
            DlssFeature dlss = feature(use);
            prepareImages(stack, command, source.width, source.height, window.getWidth(), window.getHeight());
            source.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VulkanImage depth = pass.depth.sampledHdrDepth(stack, command);
            CameraMotion camera = cameraMotion();
            if (camera != null) camera.record(stack, command, depth, this.objectMotion, this.motion);
            DlssFeature.Image colour = colour(source);
            DlssFeature.Image depthView = new DlssFeature.Image(depth.getSampledImageView(), depth.getId(),
                    depth.format, depth.width, depth.height, VK_IMAGE_ASPECT_DEPTH_BIT);
            int outputLayout = this.output.getCurrentLayout();
            // the record leaves the output sampled, even when DLSS fails
            this.output.setCurrentLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            boolean restart = history.restarts(this.worldFrame, newInstance, PackUniformProvider.cameraHistoryEpoch(),
                    !Minecraft.getInstance().options.getCameraType().isFirstPerson(), PackUniformProvider.cameraStep(),
                    camera != null);
            // DLSS takes the jitter as the content's shift, and the motion as it stands (DlssConventionTest)
            DlssUpscale.record(command, dlss, new DlssFeature.Frame(colour, depthView, colour(this.motion),
                    colour(this.output), this.jitterX, this.jitterY, 1, 1, restart), outputLayout);
            this.jitterGate.upscaled();
            return sharpened(stack, command, this.output);
        } catch (RuntimeException failure) {
            Dlss.fail("the upscale", failure);
            return source;
        }
    }

    /** {@code upscaled} sharpened, or as it is; a failure stops sharpening, never DLSS. */
    private VulkanImage sharpened(MemoryStack stack, VkCommandBuffer command, VulkanImage upscaled) {
        float strength = DlssSharpen.strength(Dlss.sharpness());
        if (strength <= 0.0F) return upscaled;
        if (!this.sharpenTried) {
            this.sharpenTried = true;
            this.sharpen = DlssSharpen.create();
        }
        if (this.sharpen == null) return upscaled;
        try {
            if (this.sharpened == null || this.sharpened.width != upscaled.width
                    || this.sharpened.height != upscaled.height) {
                VulkanImage made = VulkanImage.builder(upscaled.width, upscaled.height)
                        .setFormat(VK_FORMAT_R8G8B8A8_UNORM)
                        .setUsage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                        .setLinearFiltering(true).setClamp(true).createVulkanImage();
                if (this.sharpened != null) this.sharpened.free();
                this.sharpened = made;
            }
            this.sharpen.record(stack, command, upscaled, this.sharpened, strength);
            return this.sharpened;
        } catch (RuntimeException failure) {
            ChimeraMod.LOGGER.warn("[chimera] dlss: sharpening failed, so it is off until restart: {}",
                    failure.toString());
            HandleRetirement.retire(this.sharpen::close);
            this.sharpen = null;
            return upscaled;
        }
    }

    private DlssFeature feature(Use use) {
        if (use.equals(this.featureUse)) return this.feature;
        releaseFeature();
        this.feature = Dlss.createFeature(use.upscale(), use.model(), use.windowWidth(), use.windowHeight());
        this.featureUse = use;
        return this.feature;
    }

    /** The camera motion pass, built once; null when it fails to build, which leaves the motion zero. */
    private CameraMotion cameraMotion() {
        if (!this.cameraMotionBuilt) {
            this.cameraMotionBuilt = true;
            this.cameraMotion = CameraMotion.create();
        }
        return this.cameraMotion;
    }

    private void releaseFeature() {
        DlssFeature released = this.feature;
        this.feature = null;
        this.featureUse = null;
        if (released != null) HandleRetirement.retire(released::close);
    }

    private void prepareImages(MemoryStack stack, VkCommandBuffer command, int renderWidth, int renderHeight,
            int windowWidth, int windowHeight) {
        // made before the old one is freed, so a failed allocation leaves no freed image in a field
        if (this.output == null || this.output.width != windowWidth || this.output.height != windowHeight) {
            VulkanImage made = VulkanImage.builder(windowWidth, windowHeight).setFormat(VK_FORMAT_R8G8B8A8_UNORM)
                    .setUsage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .setLinearFiltering(true).setClamp(true).createVulkanImage();
            if (this.output != null) this.output.free();
            this.output = made;
        }
        if (this.motion == null || this.motion.width != renderWidth || this.motion.height != renderHeight) {
            VulkanImage made = VulkanImage.builder(renderWidth, renderHeight).setFormat(VK_FORMAT_R16G16_SFLOAT)
                    .setUsage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .createVulkanImage();
            if (this.motion != null) this.motion.free();
            this.motion = made;
            // no motion where the camera motion pass doesn't build
            clear(stack, command, this.motion);
        }
        // beginLevel sizes it to the world; this covers a frame that skipped it
        if (this.objectMotion == null) {
            sizeObjectMotion(renderWidth, renderHeight);
            clear(stack, command, this.objectMotion);
        }
    }

    /**
     * Readies things' own motion before the world draws, outside any render pass: sized to the world and zeroed, so
     * a tag from an earlier frame never stands. Only while DLSS reads it or programs write it (ObjectMotionOutput).
     */
    void beginLevel(VkCommandBuffer command, int width, int height) {
        if (!Dlss.on() && !ChimeraEntityBridge.drawsMotion()) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            sizeObjectMotion(width, height);
            clear(stack, command, this.objectMotion);
        } catch (RuntimeException failure) {
            // the pack loads again without DLSS, and so without the target
            Dlss.fail("the object motion target", failure);
        }
    }

    /** The target world programs write things' own motion to; null until a frame readies it. */
    VulkanImage objectMotionTarget() {
        return this.objectMotion;
    }

    /** Remakes the object motion image at this size unless it is; a new one holds garbage until cleared. */
    private void sizeObjectMotion(int width, int height) {
        if (this.objectMotion != null && this.objectMotion.width == width && this.objectMotion.height == height) {
            return;
        }
        VulkanImage made = VulkanImage.builder(width, height).setFormat(GeometryOutputPlan.OBJECT_MOTION_FORMAT)
                .setUsage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
                        | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT).createVulkanImage();
        if (this.objectMotion != null) this.objectMotion.free();
        this.objectMotion = made;
    }

    /** Zeroes {@code image}, which ends sampled; a zero depth tag means nothing wrote there. */
    private static void clear(MemoryStack stack, VkCommandBuffer command, VulkanImage image) {
        image.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        vkCmdClearColorImage(command, image.getId(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VkClearColorValue.calloc(stack), VkImageSubresourceRange.calloc(stack)
                        .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1));
        image.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    private static DlssFeature.Image colour(VulkanImage image) {
        return new DlssFeature.Image(image.getImageView(), image.getId(), image.format, image.width, image.height,
                VK_IMAGE_ASPECT_COLOR_BIT);
    }

    /** Releases DLSS and frees the images once no frame uses them; the next upscale remakes them. */
    void cleanUp() {
        releaseFeature();
        if (this.output != null) this.output.free();
        if (this.motion != null) this.motion.free();
        if (this.sharpened != null) this.sharpened.free();
        if (this.objectMotion != null) this.objectMotion.free();
        this.output = null;
        this.motion = null;
        this.objectMotion = null;
        this.sharpened = null;
    }

    /** Also retires the motion pass, which outlives resizes and pack reloads; for the final teardown. */
    void close() {
        cleanUp();
        if (this.cameraMotion != null) this.cameraMotion.close();
        this.cameraMotion = null;
        this.cameraMotionBuilt = false;
        if (this.sharpen != null) this.sharpen.close();
        this.sharpen = null;
        this.sharpenTried = false;
    }
}
