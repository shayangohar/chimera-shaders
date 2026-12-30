// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/**
 * An atlas sprite whose animation is vanilla's own, as read from its ticker.
 *
 * @param source  the atlas's entry for the sprite
 * @param ticker  the vanilla ticker behind it, which keeps the counters while the GPU path is away
 * @param levels  mip levels the sprite has texels in, which can be fewer than the atlas's
 * @param columns frames along the image's x
 * @param frames  the image's frames in use, each once
 * @param entries the place in {@code frames} of the one each entry of the animation shows
 * @param times   ticks each entry is shown for
 * @param entry   the entry shown now
 * @param elapsed ticks it has been shown for
 */
record AnimatedSprite(TextureAtlasSprite.Ticker source, Object ticker, int x, int y, int width, int height,
        NativeImage[] images, int levels, int columns, int[] frames, int[] entries, int[] times, boolean interpolated,
        int entry, int elapsed) {
    /** Texels of one frame with its mip levels. */
    int texels() {
        int texels = 0;
        for (int level = 0; level < levels; level++) texels += (width >> level) * (height >> level);
        return texels;
    }

    /** Buffer memory it needs: each frame in use, once, and its part of a batch. */
    long bytes() {
        return ((long) frames.length * texels() + jobWords()) * Integer.BYTES;
    }

    /** Words of a batch that shows it anew. */
    int jobWords() {
        int words = SpriteShader.JOB_WORDS;
        for (int level = 0; level < levels; level++) {
            words += SpriteShader.tiles(width >> level, height >> level) * SpriteShader.TILE_WORDS;
        }
        return words;
    }

    /** Levels a sprite of this size has texels in, as SpriteContents.upload stops at the first without any. */
    static int levels(int width, int height, int images) {
        int levels = 0;
        while (levels < images && width >> levels > 0 && height >> levels > 0) levels++;
        return levels;
    }
}
