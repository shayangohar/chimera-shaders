// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.config.ChimeraConfig;
import net.chimera.framegen.FrameGeneration;
import net.chimera.framegen.Streamline;
import net.chimera.render.shader.CameraPair;
import net.chimera.render.shader.PackUniformProvider;
import net.minecraft.client.Minecraft;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;

import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_STORAGE_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdCopyImage;
import static org.lwjgl.vulkan.VK10.vkCmdDispatch;

/**
 * Hands Frame Generation each world frame's inputs: the world's depth and motion turned from GL's row order to
 * the window's, the frame as it stands before the interface draws, and the camera.
 */
final class FrameGenerationFeed implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    private static final int STORED = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    private static final int COPIED = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
            | VK_IMAGE_USAGE_STORAGE_BIT;
    static final String SOURCE = String.format(Locale.ROOT, """
            #version 450
            layout(local_size_x = %d, local_size_y = %d) in;

            layout(binding = 0) uniform sampler2D worldDepth;
            layout(binding = 1) uniform sampler2D worldMotion;
            layout(binding = 2, r32f) uniform writeonly image2D depth;
            layout(binding = 3, rg16f) uniform writeonly image2D motion;

            void main() {
                ivec2 texel = ivec2(gl_GlobalInvocationID.xy);
                ivec2 size = imageSize(depth);
                if (any(greaterThanEqual(texel, size))) return;
                // the world's images keep GL's rows, bottom first; the window's start at the top
                ivec2 source = ivec2(texel.x, size.y - 1 - texel.y);
                imageStore(depth, texel, vec4(texelFetch(worldDepth, source, 0).r));
                vec2 moved = texelFetch(worldMotion, source, 0).rg;
                imageStore(motion, texel, vec4(moved.x, -moved.y, 0.0, 0.0));
            }
            """, ComputeKernel.IMAGE_GROUP, ComputeKernel.IMAGE_GROUP);

    private final ChimeraMainPass pass;
    private final long sampler = ChimeraSamplers.flat(false, true);
    private final DlssHistory history = new DlssHistory();
    private ComputeKernel kernel;
    /** Whether the kernel was built, or failed to, this session. */
    private boolean kernelBuilt;
    private VulkanImage depth;
    private VulkanImage motion;
    /** The frame before the interface. */
    private VulkanImage colour;
    private final FrameGenerationMask mask = new FrameGenerationMask();
    /** Whether this frame's inputs went to Streamline, and whether its alpha was then zeroed for the mask. */
    private boolean captured;
    private boolean cleared;
    /** Whether the mask failed this session; frames generate on without it. */
    private boolean maskFailed;

    FrameGenerationFeed(ChimeraMainPass pass) {
        this.pass = pass;
    }

    /**
     * Takes the frame's inputs once the world, the hand and the world's own effects are drawn and before the
     * interface is, screen or none. A paused game gives none, as nothing in it moves. Ends the open render pass
     * and binds the output again.
     */
    void capture() {
        if (!FrameGeneration.wantsInputs() || !worldShown()) return;
        // a frame VulkanMod skipped records nothing, and a frame without a world has last frame's depth
        if (!Renderer.isRecording() || Renderer.skipRendering || !pass.levelPhase) return;
        VkCommandBuffer command = Renderer.getCommandBuffer();
        Renderer.getInstance().endRenderPass(command);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FrameGeneration.Inputs inputs = record(stack, command);
            if (inputs != null) FrameGeneration.inputs(command, inputs);
            captured = inputs != null;
        } catch (RuntimeException failure) {
            FrameGeneration.inputsFailed(failure);
        } finally {
            pass.rebindMainTarget();
        }
    }

    /** A new frame: nothing of the last one's stands. */
    void beginFrame() {
        captured = false;
        cleared = false;
        mask.beginFrame();
    }

    /** The camera's overlays are drawn, which the mask takes as part of the frame under the interface. */
    void afterOverlays() {
        if (masked()) retake();
    }

    /** A screen has blurred the frame under it, mask or none. */
    void afterBlur() {
        retake();
    }

    private boolean masked() {
        return !maskFailed && ChimeraConfig.get().frameGenerationInterfaceMask();
    }

    /**
     * Copies the frame for Streamline again, as it now stands under the interface, where this frame's inputs
     * went; for the mask its alpha is zeroed too, for the interface to leave its opacity in. Ends the open render
     * pass and binds the output again.
     */
    private void retake() {
        if (!captured) return;
        VulkanImage frame = pass.targets.compositeFramebuffer.getColorAttachment();
        VkCommandBuffer command = Renderer.getCommandBuffer();
        Renderer.getInstance().endRenderPass(command);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (masked()) {
                mask.clear(stack, command, frame, colour);
                cleared = true;
            } else {
                copy(stack, command, frame);
            }
        } catch (RuntimeException failure) {
            maskFailed(failure);
        } finally {
            pass.rebindMainTarget();
        }
    }

    /** At the frame's end, with the output sampled: hands Streamline the interface's mask, where one was begun. */
    void finish(MemoryStack stack, VkCommandBuffer command, VulkanImage output) {
        if (!cleared) return;
        try {
            VulkanImage coverage = mask.read(stack, command, output, sampler);
            FrameGeneration.interfaceMask(command, tag(Streamline.BUFFER_UI_ALPHA, coverage, STORED));
        } catch (RuntimeException failure) {
            maskFailed(failure);
        }
    }

    private void maskFailed(RuntimeException failure) {
        maskFailed = true;
        LOGGER.warn("[chimera] Frame Generation runs without its interface mask: {}", failure.toString());
    }

    private boolean worldShown() {
        Minecraft minecraft = Minecraft.getInstance();
        return pass.targets.hdrFramebuffer != null && pass.targets.compositeFramebuffer != null
                && minecraft.getOverlay() == null && !minecraft.isPaused();
    }

    /**
     * The inputs, recorded outside any render pass. Without the motion pass or the kernel there are none, ever,
     * which fails Frame Generation where the player can see why nothing generates.
     */
    private FrameGeneration.Inputs record(MemoryStack stack, VkCommandBuffer command) {
        VulkanImage worldDepth = pass.depth.sampledHdrDepth(stack, command);
        VulkanImage worldMotion = pass.upscale.frameMotion(stack, command, worldDepth);
        ComputeKernel turner = kernel();
        if (worldMotion == null || turner == null) throw new IllegalStateException("a compute pass didn't build");
        VulkanImage frame = pass.targets.compositeFramebuffer.getColorAttachment();
        boolean remade = prepare(worldDepth.width, worldDepth.height, frame);
        turn(stack, command, turner, worldDepth, worldMotion);
        copy(stack, command, frame);
        CameraPair camera = PackUniformProvider.cameraPair();
        boolean restart = history.restarts(pass.upscale.worldFrame(), remade, camera.epoch(),
                !Minecraft.getInstance().options.getCameraType().isFirstPerson(), PackUniformProvider.cameraStep(),
                true);
        return new FrameGeneration.Inputs(FrameGenerationCamera.constants(camera, pass.upscale.jitterX(),
                pass.upscale.jitterY(), depth.width, depth.height, restart), List.of(
                tag(Streamline.BUFFER_DEPTH, depth, STORED), tag(Streamline.BUFFER_MOTION_VECTORS, motion, STORED),
                tag(Streamline.BUFFER_HUDLESS_COLOUR, colour, COPIED)));
    }

    private static Streamline.Tag tag(int buffer, VulkanImage image, int usage) {
        return new Streamline.Tag(buffer, new Streamline.Image(image.getId(), image.getImageView(),
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, image.format, image.width, image.height, usage),
                image.width, image.height);
    }

    /** The kernel, built once; null when it fails to build, which leaves Frame Generation without inputs. */
    private ComputeKernel kernel() {
        if (!this.kernelBuilt) {
            this.kernelBuilt = true;
            try {
                this.kernel = ComputeKernel.create("chimera_frame_inputs.csh", SOURCE,
                        new int[] {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                                VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE}, 0);
            } catch (RuntimeException failure) {
                LOGGER.warn("[chimera] Frame Generation has no inputs: its kernel failed: {}", failure.toString());
            }
        }
        return this.kernel;
    }

    /**
     * Makes the images at the world's and the window's sizes, each new one before the old is freed; true when
     * any was made, which breaks the frames' sequence.
     */
    private boolean prepare(int width, int height, VulkanImage frame) {
        boolean remade = false;
        if (this.depth == null || this.depth.width != width || this.depth.height != height) {
            remade = true;
            VulkanImage madeDepth = VulkanImage.builder(width, height).setFormat(VK_FORMAT_R32_SFLOAT)
                    .setUsage(STORED).createVulkanImage();
            VulkanImage madeMotion = VulkanImage.builder(width, height).setFormat(VK_FORMAT_R16G16_SFLOAT)
                    .setUsage(STORED).createVulkanImage();
            free(this.depth);
            free(this.motion);
            this.depth = madeDepth;
            this.motion = madeMotion;
        }
        if (this.colour == null || this.colour.width != frame.width || this.colour.height != frame.height
                || this.colour.format != frame.format) {
            VulkanImage made = VulkanImage.builder(frame.width, frame.height).setFormat(frame.format)
                    .setUsage(COPIED).createVulkanImage();
            free(this.colour);
            this.colour = made;
            remade = true;
        }
        return remade;
    }

    /** Writes the world's depth and motion into the window's row order; both images end sampled. */
    private void turn(MemoryStack stack, VkCommandBuffer command, ComputeKernel turner, VulkanImage worldDepth,
            VulkanImage worldMotion) {
        for (VulkanImage written : List.of(this.depth, this.motion)) {
            // VulkanMod's transitionImageLayout has no case for GENERAL and throws
            VulkanImage.transitionLayout(stack, command, written, written.getCurrentLayout(), VK_IMAGE_LAYOUT_GENERAL,
                    VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_SHADER_READ_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
        }
        ComputeKernel.FrameSlot slot = turner.currentFrame();
        turner.writeImage(slot, 0, worldDepth.getSampledImageView(), sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        turner.writeImage(slot, 1, worldMotion.getImageView(), sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        turner.writeImage(slot, 2, this.depth.getImageView(), 0L, VK_IMAGE_LAYOUT_GENERAL);
        turner.writeImage(slot, 3, this.motion.getImageView(), 0L, VK_IMAGE_LAYOUT_GENERAL);
        PackVulkanBarriers.beforeCompute(command, stack);
        turner.bind(command, stack, slot, block -> {});
        vkCmdDispatch(command, ComputeKernel.imageGroups(this.depth.width),
                ComputeKernel.imageGroups(this.depth.height), 1);
        for (VulkanImage written : List.of(this.depth, this.motion)) {
            VulkanImage.transitionLayout(stack, command, written, VK_IMAGE_LAYOUT_GENERAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    VK_ACCESS_SHADER_WRITE_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_SHADER_READ_BIT);
        }
    }

    /** Copies the output, which holds the world and the hand, before the interface draws over it. */
    private void copy(MemoryStack stack, VkCommandBuffer command, VulkanImage frame) {
        frame.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        this.colour.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        vkCmdCopyImage(command, frame.getId(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, this.colour.getId(),
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VkImageCopy.calloc(1, stack)
                        .srcSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1))
                        .dstSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1))
                        .extent(extent -> extent.set(frame.width, frame.height, 1)));
        this.colour.transitionImageLayout(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    private static void free(VulkanImage image) {
        if (image != null) image.free();
    }

    /** Frees the images once no frame uses them; the next capture remakes them. */
    void cleanUp() {
        free(this.depth);
        free(this.motion);
        free(this.colour);
        this.mask.cleanUp();
        this.depth = null;
        this.motion = null;
        this.colour = null;
    }

    /** Also retires the kernel, which outlives resizes and pack reloads; for the final teardown. */
    @Override
    public void close() {
        cleanUp();
        this.mask.close();
        if (this.kernel != null) this.kernel.close();
        this.kernel = null;
        this.kernelBuilt = false;
    }
}
