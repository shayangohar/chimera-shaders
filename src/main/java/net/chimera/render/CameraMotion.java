// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.ComputeValueBlock;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
 * DLSS's motion vectors: each pixel's point, rebuilt from depth with this frame's matrices and seen by last frame's
 * camera, as previous minus current position in render pixels and the image's own rows. Where a thing that moves
 * by itself wrote its own motion, tagged with the depth it drew at, and that depth is still the pixel's, its motion
 * stands instead; a tag that doesn't match leaves the camera's.
 */
final class CameraMotion implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** The pack hand, which moves with the camera, ends here: ChimeraHandRenderer squeezes it around the middle. */
    static final float HAND_DEPTH = 0.5F + ChimeraHandRenderer.DEPTH / 2;
    static final int GROUP_SIZE = 8;
    static final List<ComputeValueBlock.Value> VALUES = ComputeValueBlock.layout(values());
    static final String SOURCE = String.format(Locale.ROOT, """
            #version 450
            layout(local_size_x = %d, local_size_y = %d) in;

            layout(binding = 0) uniform sampler2D worldDepth;
            layout(binding = 1, rg16f) uniform writeonly image2D motion;
            // x: the motion as packHalf2x16, y: the writer's depth as bits; zero where nothing wrote
            layout(binding = 2) uniform usampler2D objectMotion;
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
                    vec4 view = gbufferProjectionInverse * vec4(vec3(current, depth) * 2.0 - 1.0, 1.0);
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
                imageStore(motion, texel, vec4(clamp(moved, -offScreen, offScreen), 0.0, 0.0));
            }
            """, GROUP_SIZE, GROUP_SIZE, ComputeValueBlock.declaration("ChimeraCameraMotionValues", VALUES, 3),
            HAND_DEPTH);

    private final ComputeKernel kernel;
    private final long sampler = ChimeraSamplers.flat(false, true);

    private CameraMotion(ComputeKernel kernel) {
        this.kernel = kernel;
    }

    /** The pass, or null, with the reason logged, when its kernel doesn't build; DLSS then runs without motion. */
    static CameraMotion create() {
        try {
            ComputeKernel kernel = ComputeKernel.create("chimera_camera_motion.csh", SOURCE,
                    new int[] {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                            VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER},
                    ComputeValueBlock.bufferSize(VALUES));
            return kernel == null ? null : new CameraMotion(kernel);
        } catch (RuntimeException failure) {
            LOGGER.warn("[chimera] dlss: the camera motion kernel failed, so no motion: {}", failure.toString());
            return null;
        }
    }

    /** The camera's values in the kernel's block, in its order. */
    private static Map<String, String> values() {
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
        return values;
    }

    /**
     * Writes the motion for sampled {@code depth} and sampled {@code objectMotion} into {@code motion}, a storage
     * image of the same size, which ends sampled; call outside any render pass.
     */
    void record(MemoryStack stack, VkCommandBuffer command, VulkanImage depth, VulkanImage objectMotion,
            VulkanImage motion) {
        // VulkanMod's transitionImageLayout has no case for GENERAL and throws
        VulkanImage.transitionLayout(stack, command, motion, motion.getCurrentLayout(), VK_IMAGE_LAYOUT_GENERAL,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
        ComputeKernel.FrameSlot frame = kernel.currentFrame();
        kernel.writeImage(frame, 0, depth.getSampledImageView(), sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        kernel.writeImage(frame, 1, motion.getImageView(), 0L, VK_IMAGE_LAYOUT_GENERAL);
        kernel.writeImage(frame, 2, objectMotion.getImageView(), sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        PackVulkanBarriers.beforeCompute(command, stack);
        kernel.bind(command, stack, frame, VALUES);
        vkCmdDispatch(command, groups(motion.width), groups(motion.height), 1);
        VulkanImage.transitionLayout(stack, command, motion, VK_IMAGE_LAYOUT_GENERAL,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_ACCESS_SHADER_WRITE_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_SHADER_READ_BIT);
    }

    static int groups(int pixels) {
        return (pixels + GROUP_SIZE - 1) / GROUP_SIZE;
    }

    @Override
    public void close() {
        kernel.close();
    }
}
