// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.IrisColorFormats;
import net.vulkanmod.vulkan.texture.VulkanImage;

import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;

/**
 * Images through which a mip level with an odd side is halved. Scaled to an even size first, every texel counts, if not
 * quite alike as in glGenerateMipmap's average. One linear blit leaves texels out, and by the last level, which packs
 * read for their exposure, that is the middle of a 1440p screen, or all but the middle of a 1080p one.
 */
final class MipScratch {
    /** The longest side of a level that goes through one; larger ones cost more and only lose lines here and there. */
    static final int LARGEST = 256;
    /** Makes an image to blit to and from. */
    interface Maker {
        VulkanImage make(int format, int width, int height);
    }

    private final Maker maker;
    /** By format, each as large as the largest level that needed one. */
    private final Map<Integer, VulkanImage> images = new HashMap<>();

    MipScratch() {
        this((format, width, height) -> VulkanImage.builder(width, height).setFormat(format)
                .setUsage(VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
                        | VK_IMAGE_USAGE_SAMPLED_BIT)
                .createVulkanImage());
    }

    MipScratch(Maker maker) {
        this.maker = maker;
    }

    /** The image for {@code target}'s chain; null when every level halves evenly, or holds integers. */
    VulkanImage of(VulkanImage target) {
        int[] size = size(target.width, target.height, target.mipLevels);
        if (size == null || IrisColorFormats.integer(target.format)) return null;
        VulkanImage known = this.images.get(target.format);
        int width = known == null ? size[0] : Math.max(size[0], known.width);
        int height = known == null ? size[1] : Math.max(size[1], known.height);
        if (known != null && known.width == width && known.height == height) return known;
        VulkanImage grown = this.maker.make(target.format, width, height);
        if (known != null) known.free();
        this.images.put(target.format, grown);
        return grown;
    }

    void free() {
        this.images.values().forEach(VulkanImage::free);
        this.images.clear();
    }

    /** The even size of the first level that goes through one, and so the largest; null without one. */
    static int[] size(int width, int height, int levels) {
        for (int level = 0; level < levels - 1; level++) {
            int across = Math.max(1, width >> level);
            int down = Math.max(1, height >> level);
            if (helps(across, down)) return new int[] {even(across), even(down)};
        }
        return null;
    }

    /** Whether a level of this size is halved through one. */
    static boolean helps(int width, int height) {
        return Math.max(width, height) <= LARGEST && (even(width) != width || even(height) != height);
    }

    static int even(int side) {
        return side == 1 ? 1 : side & ~1;
    }
}
