// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.chimera.render.ChimeraTextures;
import net.vulkanmod.vulkan.texture.SamplerManager;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.lwjgl.system.MemoryUtil;

/** Every block texture LODs show, a tile of 16 by 16 each, down to a level where a tile is one texel. */
final class LodAtlas {
    private static final int TILE = 16;
    private static final int TEXELS = TILE * TILE;
    private static final int LEVELS = 5;

    private VulkanImage image;
    /** The tiles written since the last {@link #upload}, one after the other, and where each goes. */
    private int[] texels = new int[64 * TEXELS];
    private int[] places = new int[64 * 2];
    private int tiles;

    /** A new image, which every tile is then written to again. */
    void resize(int width, int height) {
        if (image != null) image.free();
        tiles = 0;
        image = VulkanImage.builder(width, height).setFormat(VK_FORMAT_R8G8B8A8_UNORM).setMipLevels(LEVELS)
                .setUsage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT).setLinearFiltering(false)
                .setClamp(true).createVulkanImage();
        image.updateTextureSampler((byte) (SamplerManager.CLAMP_BIT | SamplerManager.USE_MIPMAPS_BIT
                | SamplerManager.MIPMAP_LINEAR_FILTERING_BIT));
    }

    void write(ByteBuffer pixels, int x, int y, int width, int height) {
        if (width != TILE || height != TILE) throw new IllegalArgumentException("a tile of " + width + "x" + height);
        if (tiles * 2 == places.length) {
            texels = Arrays.copyOf(texels, texels.length * 2);
            places = Arrays.copyOf(places, places.length * 2);
        }
        pixels.duplicate().order(ByteOrder.nativeOrder()).asIntBuffer().get(texels, tiles * TEXELS, TEXELS);
        places[tiles * 2] = x;
        places[tiles * 2 + 1] = y;
        tiles++;
    }

    void upload() {
        if (tiles > 0) ChimeraTextures.uploadInBatch(image, this::uploadRuns);
        tiles = 0;
    }

    /** Tiles side by side go up together. */
    private void uploadRuns() {
        for (int first = 0, next; first < tiles; first = next) {
            next = first + 1;
            while (next < tiles && places[next * 2 + 1] == places[first * 2 + 1]
                    && places[next * 2] == places[next * 2 - 2] + TILE) {
                next++;
            }
            upload(first, next - first);
        }
    }

    private void upload(int first, int count) {
        int[] level = Arrays.copyOfRange(texels, first * TEXELS, (first + count) * TEXELS);
        for (int i = 0; i < LEVELS; i++) {
            int side = TILE >> i;
            if (i > 0) level = halved(level, side * 2);
            ByteBuffer rows = MemoryUtil.memAlloc(level.length * Integer.BYTES);
            try {
                rows.asIntBuffer().put(sideBySide(level, count, side));
                image.uploadSubTextureAsync(i, count * side, side, places[first * 2] >> i,
                        places[first * 2 + 1] >> i, 0, 0, count * side, rows);
            } finally {
                MemoryUtil.memFree(rows);
            }
        }
    }

    /** Tiles of {@code side} texels a side, each one's rows together, as the rows of one wide picture. */
    static int[] sideBySide(int[] tiles, int count, int side) {
        int[] rows = new int[tiles.length];
        for (int tile = 0; tile < count; tile++) {
            for (int row = 0; row < side; row++) {
                System.arraycopy(tiles, (tile * side + row) * side, rows, (row * count + tile) * side, side);
            }
        }
        return rows;
    }

    /** Each tile at half its {@code side}, every texel the mean of four. */
    static int[] halved(int[] tiles, int side) {
        int half = side / 2;
        int[] smaller = new int[tiles.length / 4];
        for (int i = 0; i < smaller.length; i++) {
            int tile = i / (half * half);
            int from = tile * side * side + i % (half * half) / half * 2 * side + i % half * 2;
            smaller[i] = mean(tiles[from], tiles[from + 1], tiles[from + side], tiles[from + side + 1]);
        }
        return smaller;
    }

    private static int mean(int first, int second, int third, int fourth) {
        int mean = 0;
        for (int shift = 0; shift < Integer.SIZE; shift += Byte.SIZE) {
            int sum = (first >>> shift & 255) + (second >>> shift & 255) + (third >>> shift & 255)
                    + (fourth >>> shift & 255);
            mean |= (sum + 2) / 4 << shift;
        }
        return mean;
    }

    /** Null before Distant Horizons' first frame. */
    VulkanImage image() {
        return image;
    }
}
