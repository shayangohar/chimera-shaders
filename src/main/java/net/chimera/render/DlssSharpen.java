// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B10G11R11_UFLOAT_PACK32;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16B16A16_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16B16A16_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.vkCmdDispatch;

/** Sharpening after DLSS: an unsharp mask over the four neighbours, held to their range so it adds no halos. */
final class DlssSharpen implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** The strength at the slider's top; past it, flat texture turns grainy. */
    static final float FULL_STRENGTH = 1.5F;
    /** One float, padded to std140's sixteen bytes. */
    static final int BLOCK_SIZE = 16;
    static final String SOURCE = source("rgba8");

    /** The kernel storing in {@code qualifier}, the format of the image it writes. */
    static String source(String qualifier) {
        return String.format(Locale.ROOT, """
            #version 450
            layout(local_size_x = %d, local_size_y = %d) in;

            layout(binding = 0) uniform sampler2D upscaled;
            layout(binding = 1, %s) uniform writeonly image2D sharpened;
            layout(std140, binding = 2) uniform ChimeraSharpenValues {
                float strength;
            };

            vec3 tap(ivec2 texel, ivec2 last) {
                return texelFetch(upscaled, clamp(texel, ivec2(0), last), 0).rgb;
            }

            void main() {
                ivec2 texel = ivec2(gl_GlobalInvocationID.xy);
                ivec2 size = imageSize(sharpened);
                if (any(greaterThanEqual(texel, size))) return;
                ivec2 last = size - 1;
                vec4 centre = texelFetch(upscaled, texel, 0);
                vec3 up = tap(texel + ivec2(0, 1), last);
                vec3 down = tap(texel - ivec2(0, 1), last);
                vec3 right = tap(texel + ivec2(1, 0), last);
                vec3 left = tap(texel - ivec2(1, 0), last);
                vec3 low = min(centre.rgb, min(min(up, down), min(right, left)));
                vec3 high = max(centre.rgb, max(max(up, down), max(right, left)));
                vec3 detail = centre.rgb - (up + down + right + left) * 0.25;
                imageStore(sharpened, texel, vec4(clamp(centre.rgb + strength * detail, low, high), centre.a));
            }
            """, ComputeKernel.IMAGE_GROUP, ComputeKernel.IMAGE_GROUP, qualifier);
    }

    private final ComputeKernel kernel;
    private final long sampler = ChimeraSamplers.flat(false, true);

    private DlssSharpen(ComputeKernel kernel) {
        this.kernel = kernel;
    }

    /** The storage qualifier for an image in {@code format}, or null where the kernel doesn't write one. */
    static String qualifier(int format) {
        return switch (format) {
            case VK_FORMAT_R8G8B8A8_UNORM -> "rgba8";
            case VK_FORMAT_R16G16B16A16_SFLOAT -> "rgba16f";
            case VK_FORMAT_R32G32B32A32_SFLOAT -> "rgba32f";
            case VK_FORMAT_B10G11R11_UFLOAT_PACK32 -> "r11f_g11f_b10f";
            case VK_FORMAT_R16G16B16A16_UNORM -> "rgba16";
            default -> null;
        };
    }

    /**
     * The pass storing in {@code qualifier}, or null, with the reason logged, when its kernel doesn't build; DLSS
     * then runs unsharpened.
     */
    static DlssSharpen create(String qualifier) {
        try {
            ComputeKernel kernel = ComputeKernel.create("chimera_dlss_sharpen.csh", source(qualifier),
                    new int[] {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE},
                    BLOCK_SIZE);
            return kernel == null ? null : new DlssSharpen(kernel);
        } catch (RuntimeException failure) {
            LOGGER.warn("[chimera] DLSS sharpening unavailable: {}", failure.toString());
            return null;
        }
    }

    /** The kernel's strength for a slider at {@code sharpness}, from 0 to 1. */
    static float strength(float sharpness) {
        return Math.clamp(sharpness, 0.0F, 1.0F) * FULL_STRENGTH;
    }

    /**
     * Writes {@code upscaled}, sampled, into {@code sharpened}, an RGBA8 storage image of the same size, which ends
     * sampled; call outside any render pass.
     */
    void record(MemoryStack stack, VkCommandBuffer command, VulkanImage upscaled, VulkanImage sharpened,
            float strength) {
        VulkanImage.transitionLayout(stack, command, sharpened, sharpened.getCurrentLayout(), VK_IMAGE_LAYOUT_GENERAL,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_SHADER_READ_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_ACCESS_SHADER_WRITE_BIT);
        ComputeKernel.FrameSlot frame = kernel.currentFrame();
        kernel.writeImage(frame, 0, upscaled.getImageView(), sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        kernel.writeImage(frame, 1, sharpened.getImageView(), 0L, VK_IMAGE_LAYOUT_GENERAL);
        PackVulkanBarriers.beforeCompute(command, stack);
        kernel.bind(command, stack, frame, block -> block.putFloat(0, strength));
        vkCmdDispatch(command, ComputeKernel.imageGroups(sharpened.width),
                ComputeKernel.imageGroups(sharpened.height), 1);
        VulkanImage.transitionLayout(stack, command, sharpened, VK_IMAGE_LAYOUT_GENERAL,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_ACCESS_SHADER_WRITE_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_SHADER_READ_BIT);
    }

    @Override
    public void close() {
        kernel.close();
    }
}
