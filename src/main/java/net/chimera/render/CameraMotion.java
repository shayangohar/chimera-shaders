// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.ComputeValueBlock;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdDispatch;

/**
 * DLSS's motion vectors: each pixel's point, rebuilt from depth and seen by last frame's camera, as previous minus
 * current position in render pixels and stored rows. A thing that moved by itself keeps its own motion where its
 * depth tag is still the pixel's. Where the world is empty Distant Horizons' LODs stand in, which have a depth and a
 * projection of their own; a kernel for frames with them writes both depths into one as well.
 */
final class CameraMotion implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** The pack hand, which moves with the camera, ends here: ChimeraHandRenderer squeezes it around the middle. */
    static final float HAND_DEPTH = 0.5F + ChimeraHandRenderer.DEPTH / 2;
    static final List<ComputeValueBlock.Value> VALUES = ComputeValueBlock.layout(values(false));
    static final List<ComputeValueBlock.Value> LOD_VALUES = ComputeValueBlock.layout(values(true));
    private static final int[] IMAGES = {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
            VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
            VK_DESCRIPTOR_TYPE_STORAGE_IMAGE};
    /** How many of {@link #IMAGES} a frame without LODs has. */
    private static final int WORLD_IMAGES = 3;
    private static final String LOD_IMAGES = """

            layout(binding = 3) uniform sampler2D lodDepth;
            layout(binding = 4, r32f) uniform writeonly image2D joinedDepth;
            // the largest float below 1
            const float BEFORE_SKY = 0.99999994;
            """;
    private static final String LOD_VIEW = """

                    float lod = depth < 1.0 ? 1.0 : texelFetch(lodDepth, texel, 0).r;
                    if (lod < 1.0) {
                        view = dhProjectionInverse * vec4(vec3(current, lod) * 2.0 - 1.0, 1.0);
                        vec4 clip = gbufferProjection * view;
                        // past the world's far plane, but still nearer than the sky
                        depth = min(clip.z / clip.w * 0.5 + 0.5, BEFORE_SKY);
                    }""";
    private static final String KERNEL = """
            #version 450
            layout(local_size_x = %d, local_size_y = %d) in;

            layout(binding = 0) uniform sampler2D worldDepth;
            layout(binding = 1, rg16f) uniform writeonly image2D motion;
            // x: the motion as packHalf2x16, y: the writer's depth as bits; zero where nothing wrote
            layout(binding = 2) uniform usampler2D objectMotion;%s
            %s
            const float HAND_DEPTH = %s;

            void main() {
                ivec2 texel = ivec2(gl_GlobalInvocationID.xy);
                ivec2 size = imageSize(motion);
                if (any(greaterThanEqual(texel, size))) return;
                vec2 offScreen = vec2(size) * 2.0;
                float depth = texelFetch(worldDepth, texel, 0).r;
                vec2 moved = vec2(0.0);
                uvec2 object = texelFetch(objectMotion, texel, 0).xy;
                if (depth < HAND_DEPTH) {
                    // the pack hand moves with the camera
                } else if (object.y != 0u && uintBitsToFloat(object.y) == depth) {
                    moved = unpackHalf2x16(object.x);
                } else {
                    vec2 current = (vec2(texel) + 0.5) / vec2(size);
                    vec4 view = gbufferProjectionInverse * vec4(vec3(current, depth) * 2.0 - 1.0, 1.0);%s
                    vec3 player = (gbufferModelViewInverse * vec4(view.xyz / view.w, 1.0)).xyz;
                    // the sky is out of reach, so it only turns with the camera
                    if (depth < 1.0) {
                        player += vec3(cameraPositionInt - previousCameraPositionInt)
                                + (cameraPositionFract - previousCameraPositionFract);
                    }
                    vec4 clip = gbufferPreviousProjection * (gbufferPreviousModelView * vec4(player, 1.0));
                    // a point behind last frame's camera points off screen, so DLSS drops its history
                    moved = clip.w > 0.0 ? (clip.xy / clip.w * 0.5 + 0.5 - current) * vec2(size) : offScreen;
                }
                // a point by the eye can fly far off screen, past what a half float holds
                imageStore(motion, texel, vec4(clamp(moved, -offScreen, offScreen), 0.0, 0.0));%s
            }
            """;
    static final String SOURCE = source(false);
    static final String LOD_SOURCE = source(true);

    private final ComputeKernel kernel;
    /** The kernel for frames with LODs, made on the first; null before, and when it doesn't build. */
    private ComputeKernel lodKernel;
    private boolean lodKernelBuilt;
    private final long sampler = ChimeraSamplers.flat(false, true);

    private CameraMotion(ComputeKernel kernel) {
        this.kernel = kernel;
    }

    /** The pass, or null, with the reason logged, when its kernel doesn't build; DLSS then runs without motion. */
    static CameraMotion create() {
        try {
            ComputeKernel kernel = ComputeKernel.create("chimera_camera_motion.csh", SOURCE,
                    Arrays.copyOf(IMAGES, WORLD_IMAGES), ComputeValueBlock.bufferSize(VALUES));
            return kernel == null ? null : new CameraMotion(kernel);
        } catch (RuntimeException failure) {
            LOGGER.warn("[chimera] dlss: the camera motion kernel failed, so no motion: {}", failure.toString());
            return null;
        }
    }

    /** Whether frames with LODs can have theirs; without, LODs count as sky. */
    boolean takesLods() {
        if (!lodKernelBuilt) {
            lodKernelBuilt = true;
            try {
                lodKernel = ComputeKernel.create("chimera_lod_motion.csh", LOD_SOURCE, IMAGES,
                        ComputeValueBlock.bufferSize(LOD_VALUES));
            } catch (RuntimeException failure) {
                LOGGER.warn("[chimera] dlss: no motion for LODs, as their kernel failed: {}", failure.toString());
            }
        }
        return lodKernel != null;
    }

    private static String source(boolean lods) {
        return String.format(Locale.ROOT, KERNEL, ComputeKernel.IMAGE_GROUP, ComputeKernel.IMAGE_GROUP,
                lods ? LOD_IMAGES : "", ComputeValueBlock.declaration("ChimeraCameraMotionValues",
                        lods ? LOD_VALUES : VALUES, lods ? IMAGES.length : WORLD_IMAGES), HAND_DEPTH,
                lods ? LOD_VIEW : "", lods ? "\n    imageStore(joinedDepth, texel, vec4(depth));" : "");
    }

    /** The camera's values in the kernel's block, in its order. */
    private static Map<String, String> values(boolean lods) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("gbufferProjectionInverse", "mat4");
        values.put("gbufferModelViewInverse", "mat4");
        values.put("gbufferPreviousModelView", "mat4");
        values.put("gbufferPreviousProjection", "mat4");
        // whole blocks and fractions apart, so the move stays exact far from the origin
        values.put("cameraPositionInt", "ivec3");
        values.put("cameraPositionFract", "vec3");
        values.put("previousCameraPositionInt", "ivec3");
        values.put("previousCameraPositionFract", "vec3");
        if (lods) {
            values.put("gbufferProjection", "mat4");
            values.put("dhProjectionInverse", "mat4");
        }
        return values;
    }

    /**
     * Writes the motion for sampled {@code depth} and sampled {@code objectMotion} into {@code motion}, a storage
     * image of the same size, which ends sampled; call outside any render pass.
     */
    void record(MemoryStack stack, VkCommandBuffer command, VulkanImage depth, VulkanImage objectMotion,
            VulkanImage motion) {
        writable(stack, command, motion);
        ComputeKernel.FrameSlot frame = worldImages(kernel, depth, objectMotion, motion);
        dispatch(stack, command, kernel, frame, VALUES, motion);
        readable(stack, command, motion);
    }

    /**
     * The same for a frame with LODs, whose sampled depth is {@code lods}: the motion covers them, and {@code joined},
     * a storage image that ends sampled, is the world's depth with theirs in its projection. Asks {@link #takesLods}
     * first.
     */
    void record(MemoryStack stack, VkCommandBuffer command, VulkanImage depth, VulkanImage lods,
            VulkanImage objectMotion, VulkanImage motion, VulkanImage joined) {
        writable(stack, command, motion);
        writable(stack, command, joined);
        ComputeKernel.FrameSlot frame = worldImages(lodKernel, depth, objectMotion, motion);
        lodKernel.writeImage(frame, 3, lods.getSampledImageView(), sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        lodKernel.writeImage(frame, 4, joined.getImageView(), 0L, VK_IMAGE_LAYOUT_GENERAL);
        dispatch(stack, command, lodKernel, frame, LOD_VALUES, motion);
        readable(stack, command, motion);
        readable(stack, command, joined);
    }

    private ComputeKernel.FrameSlot worldImages(ComputeKernel kernel, VulkanImage depth, VulkanImage objectMotion,
            VulkanImage motion) {
        ComputeKernel.FrameSlot frame = kernel.currentFrame();
        kernel.writeImage(frame, 0, depth.getSampledImageView(), sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        kernel.writeImage(frame, 1, motion.getImageView(), 0L, VK_IMAGE_LAYOUT_GENERAL);
        kernel.writeImage(frame, 2, objectMotion.getImageView(), sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        return frame;
    }

    private static void dispatch(MemoryStack stack, VkCommandBuffer command, ComputeKernel kernel,
            ComputeKernel.FrameSlot frame, List<ComputeValueBlock.Value> values, VulkanImage size) {
        PackVulkanBarriers.beforeCompute(command, stack);
        kernel.bind(command, stack, frame, values);
        vkCmdDispatch(command, ComputeKernel.imageGroups(size.width), ComputeKernel.imageGroups(size.height), 1);
    }

    // VulkanMod's transitionImageLayout has no case for GENERAL and throws
    private static void writable(MemoryStack stack, VkCommandBuffer command, VulkanImage image) {
        VulkanImage.transitionLayout(stack, command, image, image.getCurrentLayout(), VK_IMAGE_LAYOUT_GENERAL,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
    }

    private static void readable(MemoryStack stack, VkCommandBuffer command, VulkanImage image) {
        VulkanImage.transitionLayout(stack, command, image, VK_IMAGE_LAYOUT_GENERAL,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_ACCESS_SHADER_WRITE_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_SHADER_READ_BIT);
    }

    @Override
    public void close() {
        kernel.close();
        if (lodKernel != null) lodKernel.close();
    }
}
