// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.chimera.framegen.FrameGeneration;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.PackUniformProvider;
import net.chimera.shaderpack.GeometryOutputPlan;
import net.chimera.shaderpack.IrisColorFormats;
import net.chimera.shaderpack.WorldJitter;
import net.chimera.upscale.Upscale;
import net.chimera.upscale.UpscaleFrame;
import net.chimera.upscale.UpscaleInstance;
import net.chimera.upscale.UpscaleJitter;
import net.chimera.upscale.UpscalePass;
import net.chimera.upscale.Upscaler;
import net.minecraft.client.Minecraft;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageSubresourceRange;

import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.*;

/**
 * The upscaler from the pack's last world image to the window. Its instance and images are made on first use and
 * remade when what they serve changes.
 */
final class PackFinalUpscale {
    /** What an upscaler is made for; a change remakes it. */
    private record Use(Upscale upscale, String variant, int windowWidth, int windowHeight, int format, boolean hdr,
                       boolean alpha) {}

    /** A frame's depth, that of the LODs where the world is empty, and the motion of what it shows. */
    record View(VulkanImage depth, VulkanImage motion) {}

    private final ChimeraMainPass pass;
    private UpscaleInstance instance;
    private Use instanceUse;
    private VulkanImage motion;
    /** Things' own motion this frame, depth-tagged (CameraMotion). */
    private VulkanImage objectMotion;
    /** The world's depth with the LODs', in frames that have any. */
    private VulkanImage joinedDepth;
    private VulkanImage output;
    /** The colour in half floats, while the pack's own format is one the upscaler can't read. */
    private VulkanImage readable;
    private CameraMotion cameraMotion;
    /** Whether the camera motion pass was built, or failed to, this session. */
    private boolean cameraMotionBuilt;
    private VulkanImage sharpened;
    private final Map<String, DlssSharpen> sharpens = new HashMap<>();
    private final DlssHistory history = new DlssHistory();
    private final DlssJitterGate jitterGate = new DlssJitterGate();
    /** World frames begun this session. */
    private long worldFrame;
    /** When the last upscale was recorded. */
    private long upscaledAt;
    /** The world frame whose motion the motion image holds. */
    private long motionFrame = -1;
    /** Whether the joined depth is of that frame too. */
    private boolean depthJoined;
    /** This frame's jitter in render pixels, which the world's draws took; zero when it isn't upscaled. */
    private float jitterX;
    private float jitterY;
    private final PackReload reload = new PackReload();

    PackFinalUpscale(ChimeraMainPass pass) {
        this.pass = pass;
    }

    /** Picks this frame's jitter before the world draws: the next in the cycle, or none when it isn't upscaled. */
    void beginFrame() {
        this.worldFrame++;
        // a pack loads for an upscaler jittered with its own TAA off, and for LODs; once that or its settings change it
        // loads again
        PackReload.Load wanted = PackReload.Load.wanted(pass.packLoaded());
        PackReload.Load loaded = PackReload.Load.loaded();
        if (this.reload.check(wanted, loaded,
                () -> ChimeraRenderer.reloadPack() != ChimeraRenderer.PackRequestResult.NOT_READY)) {
            ChimeraMod.LOGGER.info("[chimera] {}: reloading the pack{}",
                    wanted.lods() == loaded.lods() ? "upscaling" : "Distant Horizons",
                    wanted.jitter() == loaded.jitter() && wanted.lods() == loaded.lods() ? " for new settings" : "");
        }
        Upscale upscale = pass.targets.upscale();
        Framebuffer window = pass.targets.compositeFramebuffer;
        // the loaded pack's world programs shift only when the load took the jitter; without the motion pass DLSS
        // starts afresh each frame, and a jittered frame alone would shake
        boolean motion = !this.cameraMotionBuilt || this.cameraMotion != null;
        boolean jitters = this.jitterGate.beginFrame(upscale != null && window != null && Upscaler.on()
                && WorldJitter.enabled() && motion);
        float[] offset = jitters ? UpscaleJitter.offset(this.worldFrame,
                UpscaleJitter.phases(window.getWidth(), upscale.width())) : new float[2];
        this.jitterX = offset[0];
        this.jitterY = offset[1];
        float[] clip = jitters ? UpscaleJitter.clipUnits(offset, upscale.width(), upscale.height()) : new float[2];
        PackUniformProvider.setClipJitter(clip[0], clip[1]);
        WorldMipBias.set(mipBias(jitters, upscale, window == null ? 0 : window.getWidth(), Upscaler.mipBiasOffset()));
    }

    /**
     * The world's texture LOD bias this frame: NVIDIA's with the player's {@code offset} for a jittered frame DLSS
     * upscales, else none, since finer levels alias in a single frame and only the jittered history resolves them.
     */
    static float mipBias(boolean jitters, Upscale upscale, int windowWidth, float offset) {
        return jitters ? WorldMipBias.of(upscale.width(), windowWidth) + offset : 0.0F;
    }

    /** Whether {@code source} is upscaled this frame; integers are no colour to show. */
    boolean runs(VulkanImage source) {
        return !IrisColorFormats.integer(source.format) && runs(pass.targets.upscale(), Upscaler.on(),
                pass.targets.compositeFramebuffer != null, source.width, source.height);
    }

    /** Whether the upscaler takes a {@code width} x {@code height} image: it runs, and the targets have that size. */
    static boolean runs(Upscale upscale, boolean on, boolean window, int width, int height) {
        return upscale != null && on && window && width == upscale.width() && height == upscale.height();
    }

    /**
     * {@code source} upscaled to the window, or {@code source} itself for the resolve to stretch when nothing
     * upscales it or that fails. A run ends the open render pass.
     */
    VulkanImage upscale(VkCommandBuffer command, VulkanImage source) {
        return upscale(command, source, false, false, VK_FORMAT_R8G8B8A8_UNORM);
    }

    /**
     * {@code source}, a pack target in the middle of its post chain, upscaled in its own format where a compute can
     * write that: HDR for a float target, its alpha kept where the upscaler takes one.
     */
    VulkanImage upscaleTarget(VkCommandBuffer command, VulkanImage source) {
        boolean hdr = floatFormat(source.format);
        int format = PackPassComputes.storageSupported(source.format) ? source.format
                : hdr ? VK_FORMAT_R16G16B16A16_SFLOAT : VK_FORMAT_R8G8B8A8_UNORM;
        return upscale(command, source, hdr, true, format);
    }

    static boolean floatFormat(int format) {
        return switch (format) {
            case VK_FORMAT_R16G16B16A16_SFLOAT, VK_FORMAT_R32G32B32A32_SFLOAT, VK_FORMAT_B10G11R11_UFLOAT_PACK32 ->
                    true;
            default -> false;
        };
    }

    private VulkanImage upscale(VkCommandBuffer command, VulkanImage source, boolean hdr, boolean alpha,
            int outputFormat) {
        if (!runs(source)) return source;
        Framebuffer window = pass.targets.compositeFramebuffer;
        Renderer.getInstance().endRenderPass(command);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VulkanImage taken = readable(stack, command, source);
            Use use = new Use(pass.targets.upscale(), Upscaler.variant(), window.getWidth(), window.getHeight(),
                    taken.format, hdr, alpha);
            boolean newInstance = !use.equals(this.instanceUse);
            UpscaleInstance upscaler = instance(use);
            prepareImages(stack, command, source.width, source.height, window.getWidth(), window.getHeight(),
                    outputFormat);
            taken.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VulkanImage depth = pass.depth.sampledHdrDepth(stack, command);
            CameraMotion camera = cameraMotion();
            if (camera != null) depth = recordMotion(stack, command, camera, depth);
            UpscaleFrame.Image colour = colour(taken);
            UpscaleFrame.Image depthView = depth == this.joinedDepth ? colour(depth)
                    : new UpscaleFrame.Image(depth.getSampledImageView(), depth.getId(), depth.format, depth.width,
                            depth.height, VK_IMAGE_ASPECT_DEPTH_BIT);
            int outputLayout = this.output.getCurrentLayout();
            // the record leaves the output sampled, even when the upscaler fails
            this.output.setCurrentLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            boolean restart = history.restarts(this.worldFrame, newInstance, PackUniformProvider.cameraHistoryEpoch(),
                    !Minecraft.getInstance().options.getCameraType().isFirstPerson(), PackUniformProvider.cameraStep(),
                    camera != null);
            // the jitter goes as the content's shift, and the motion as it stands (DlssConventionTest)
            UpscalePass.record(command, upscaler, new UpscaleFrame(colour, depthView, colour(this.motion),
                    colour(this.output), this.jitterX, this.jitterY, 1, 1, restart, Upscaler.sharpness(), view()),
                    outputLayout);
            this.jitterGate.upscaled();
            return upscaler.sharpens() ? this.output : sharpened(stack, command, this.output);
        } catch (RuntimeException failure) {
            Upscaler.fail("the upscale", failure);
            return source;
        }
    }

    /** {@code source}, or a copy where the upscaler has no name for its format, as FSR has none for RGBA16. */
    private VulkanImage readable(MemoryStack stack, VkCommandBuffer command, VulkanImage source) {
        if (Upscaler.reads(source.format)) return source;
        if (this.readable == null || this.readable.width != source.width || this.readable.height != source.height) {
            VulkanImage made = VulkanImage.builder(source.width, source.height)
                    .setFormat(VK_FORMAT_R16G16B16A16_SFLOAT)
                    .setUsage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .setLinearFiltering(true).setClamp(true).createVulkanImage();
            if (this.readable != null) this.readable.free();
            this.readable = made;
        }
        PackTargetImages.blit(stack, command, source, this.readable);
        return this.readable;
    }

    /** The world's camera, and the time since the last upscale. */
    private UpscaleFrame.View view() {
        long now = System.nanoTime();
        float millis = (now - this.upscaledAt) / 1.0e6F;
        this.upscaledAt = now;
        Matrix4f projection = PackUniformProvider.cameraPair().projection();
        return new UpscaleFrame.View(FrameGenerationCamera.near(projection), FrameGenerationCamera.far(projection),
                FrameGenerationCamera.fieldOfView(projection), millis);
    }

    /**
     * This frame as a generator sees it, for the world's sampled {@code depth}: what the upscaler took, else recorded
     * now, outside any render pass. Null where the motion pass doesn't build.
     */
    View frameView(MemoryStack stack, VkCommandBuffer command, VulkanImage depth) {
        if (this.motionFrame != this.worldFrame || this.motion == null || this.motion.width != depth.width
                || this.motion.height != depth.height) {
            CameraMotion camera = cameraMotion();
            if (camera == null) return null;
            prepareMotion(stack, command, depth.width, depth.height);
            recordMotion(stack, command, camera, depth);
        }
        return new View(this.depthJoined ? this.joinedDepth : depth, this.motion);
    }

    /** Records the frame's motion, and returns the depth it is of: the world's {@code depth}, or with the LODs'. */
    private VulkanImage recordMotion(MemoryStack stack, VkCommandBuffer command, CameraMotion camera,
            VulkanImage depth) {
        VulkanImage lods = pass.lods().drawnDepth();
        this.depthJoined = lods != null && lods.width == depth.width && lods.height == depth.height
                && camera.takesLods();
        if (this.depthJoined) {
            sizeJoinedDepth(depth.width, depth.height);
            camera.record(stack, command, depth, lods, this.objectMotion, this.motion, this.joinedDepth);
        } else {
            camera.record(stack, command, depth, this.objectMotion, this.motion);
        }
        this.motionFrame = this.worldFrame;
        return this.depthJoined ? this.joinedDepth : depth;
    }

    private void sizeJoinedDepth(int width, int height) {
        if (this.joinedDepth != null && this.joinedDepth.width == width && this.joinedDepth.height == height) return;
        VulkanImage made = VulkanImage.builder(width, height).setFormat(VK_FORMAT_R32_SFLOAT)
                .setUsage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT).createVulkanImage();
        if (this.joinedDepth != null) this.joinedDepth.free();
        this.joinedDepth = made;
    }

    /** World frames begun this session; a gap in what a consumer saw means frames it missed. */
    long worldFrame() {
        return this.worldFrame;
    }

    /** This frame's jitter in render pixels and GL's rows; zero when it isn't upscaled. */
    float jitterX() {
        return this.jitterX;
    }

    float jitterY() {
        return this.jitterY;
    }

    /** {@code upscaled} sharpened, or as it is; a failure stops sharpening, never DLSS. */
    private VulkanImage sharpened(MemoryStack stack, VkCommandBuffer command, VulkanImage upscaled) {
        float strength = DlssSharpen.strength(Upscaler.sharpness());
        if (strength <= 0.0F) return upscaled;
        String qualifier = DlssSharpen.qualifier(upscaled.format);
        if (qualifier == null) return upscaled;
        // one kernel per format it stores in; a null one didn't build
        if (!this.sharpens.containsKey(qualifier)) this.sharpens.put(qualifier, DlssSharpen.create(qualifier));
        DlssSharpen sharpen = this.sharpens.get(qualifier);
        if (sharpen == null) return upscaled;
        try {
            if (this.sharpened == null || this.sharpened.width != upscaled.width
                    || this.sharpened.height != upscaled.height || this.sharpened.format != upscaled.format) {
                VulkanImage made = VulkanImage.builder(upscaled.width, upscaled.height)
                        .setFormat(upscaled.format)
                        .setUsage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                                | VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
                        .setLinearFiltering(true).setClamp(true).createVulkanImage();
                if (this.sharpened != null) this.sharpened.free();
                this.sharpened = made;
            }
            sharpen.record(stack, command, upscaled, this.sharpened, strength);
            return this.sharpened;
        } catch (RuntimeException failure) {
            ChimeraMod.LOGGER.warn("[chimera] DLSS sharpening off until restart: {}", failure.toString());
            HandleRetirement.retire(sharpen::close);
            this.sharpens.put(qualifier, null);
            return upscaled;
        }
    }

    private UpscaleInstance instance(Use use) {
        if (use.equals(this.instanceUse)) return this.instance;
        releaseInstance();
        this.instance = Upscaler.create(use.upscale(), use.windowWidth(), use.windowHeight(), use.hdr(), use.alpha());
        this.instanceUse = use;
        return this.instance;
    }

    /** The camera motion pass, built once; null when it fails to build, which leaves the motion zero. */
    private CameraMotion cameraMotion() {
        if (!this.cameraMotionBuilt) {
            this.cameraMotionBuilt = true;
            this.cameraMotion = CameraMotion.create();
        }
        return this.cameraMotion;
    }

    private void releaseInstance() {
        UpscaleInstance released = this.instance;
        this.instance = null;
        this.instanceUse = null;
        if (released != null) HandleRetirement.retire(released::close);
    }

    private void prepareImages(MemoryStack stack, VkCommandBuffer command, int renderWidth, int renderHeight,
            int windowWidth, int windowHeight, int outputFormat) {
        // made before the old one is freed, so a failed allocation leaves no freed image in a field
        if (this.output == null || this.output.width != windowWidth || this.output.height != windowHeight
                || this.output.format != outputFormat) {
            VulkanImage made = VulkanImage.builder(windowWidth, windowHeight).setFormat(outputFormat)
                    .setUsage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                            | VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
                    .setLinearFiltering(true).setClamp(true).createVulkanImage();
            if (this.output != null) this.output.free();
            this.output = made;
        }
        prepareMotion(stack, command, renderWidth, renderHeight);
    }

    /** The motion image and things' own motion at the render size. */
    private void prepareMotion(MemoryStack stack, VkCommandBuffer command, int renderWidth, int renderHeight) {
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

    /** Sizes and zeroes things' own motion before the world draws, outside any render pass, so no old tag stands. */
    void beginLevel(VkCommandBuffer command, int width, int height) {
        if (!Upscaler.on() && !ChimeraEntityBridge.drawsMotion() && !FrameGeneration.usesMotion()) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            sizeObjectMotion(width, height);
            clear(stack, command, this.objectMotion);
        } catch (RuntimeException failure) {
            // the pack loads again without what wanted the target, and so without it
            Upscaler.fail("the object motion target", failure);
            if (FrameGeneration.usesMotion()) FrameGeneration.inputsFailed(failure);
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

    private static UpscaleFrame.Image colour(VulkanImage image) {
        return new UpscaleFrame.Image(image.getImageView(), image.getId(), image.format, image.width, image.height,
                VK_IMAGE_ASPECT_COLOR_BIT);
    }

    /** Releases the upscaler and frees the images once no frame uses them; the next upscale remakes them. */
    void cleanUp() {
        releaseInstance();
        if (this.output != null) this.output.free();
        if (this.readable != null) this.readable.free();
        if (this.motion != null) this.motion.free();
        if (this.sharpened != null) this.sharpened.free();
        if (this.objectMotion != null) this.objectMotion.free();
        if (this.joinedDepth != null) this.joinedDepth.free();
        this.output = null;
        this.readable = null;
        this.motion = null;
        this.objectMotion = null;
        this.joinedDepth = null;
        this.sharpened = null;
        this.motionFrame = -1;
    }

    /** Also retires the motion pass, which outlives resizes and pack reloads; for the final teardown. */
    void close() {
        cleanUp();
        if (this.cameraMotion != null) this.cameraMotion.close();
        this.cameraMotion = null;
        this.cameraMotionBuilt = false;
        this.sharpens.values().forEach(sharpen -> {
            if (sharpen != null) sharpen.close();
        });
        this.sharpens.clear();
    }
}
