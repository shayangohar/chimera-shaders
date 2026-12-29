// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import net.vulkanmod.vulkan.texture.VulkanImage;
import sun.misc.Unsafe;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** An atlas in memory that takes the uploads VulkanMod makes to an image. */
final class MemoryAtlas extends VulkanImage {
    /** Texels by mip level. */
    int[][] texels;
    int across;

    private MemoryAtlas() {
        super(0, 0, 0, 0, 0, 0, 0, 0);
    }

    static MemoryAtlas of(int[][] texels, int across) {
        try {
            // the constructor asks a device for a sampler
            var field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            var atlas = (MemoryAtlas) ((Unsafe) field.get(null)).allocateInstance(MemoryAtlas.class);
            atlas.texels = texels;
            atlas.across = across;
            return atlas;
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    @Override
    public void uploadSubTextureAsync(int mipLevel, int width, int height, int xOffset, int yOffset,
            int unpackSkipRows, int unpackSkipPixels, int unpackRowLength, ByteBuffer buffer) {
        var source = buffer.duplicate().order(ByteOrder.nativeOrder()).asIntBuffer();
        for (int row = 0; row < height; row++) {
            source.get((unpackSkipRows + row) * unpackRowLength + unpackSkipPixels, texels[mipLevel],
                    (yOffset + row) * (across >> mipLevel) + xOffset, width);
        }
    }
}
