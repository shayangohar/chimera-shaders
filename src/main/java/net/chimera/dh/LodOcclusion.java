// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32_UINT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;

import net.vulkanmod.vulkan.memory.UniformBuffer;
import net.vulkanmod.vulkan.texture.VulkanImage;

/**
 * Darkens LODs where others are close by, as in corners. Found at half the window's width and height with few samples,
 * then smoothed as it is applied, which costs a third of what Distant Horizons' own two passes do.
 */
final class LodOcclusion {
    private final ScreenPass find = new ScreenPass("occlusion", LodFrameValues.BYTES, ScreenPass.Blend.REPLACE,
            "sampler2D");
    private final ScreenPass apply = new ScreenPass("occlude", LodFrameValues.BYTES, ScreenPass.Blend.DARKEN,
            "sampler2D", "usampler2D");
    private VulkanImage found;

    static int half(int size) {
        return (size + 1) / 2;
    }

    void prepare(int format, boolean bottomUp) {
        find.prepare(VK_FORMAT_R32_UINT, bottomUp);
        apply.prepare(format, bottomUp);
    }

    /** Darkens {@code world} where {@code depth} has LODs, with no render pass open. */
    void draw(VulkanImage world, VulkanImage depth, UniformBuffer frame, boolean bottomUp) {
        int width = half(world.width);
        int height = half(world.height);
        if (found == null || found.width != width || found.height != height) {
            rest();
            found = VulkanImage.builder(width, height).setFormat(VK_FORMAT_R32_UINT)
                    .setUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .setLinearFiltering(false).setClamp(true).createVulkanImage();
        }
        find.draw(found, bottomUp, frame, depth);
        apply.draw(world, bottomUp, frame, depth, found);
    }

    /** Gives the image back; {@link #draw} makes another. */
    void rest() {
        if (found != null) found.free();
        found = null;
    }
}
