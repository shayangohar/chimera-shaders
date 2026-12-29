// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceMetadata;
import net.vulkanmod.render.texture.SpriteUtil;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** An atlas of animated sprites as the game makes them, ticked by the game's tickers through VulkanMod's mixins. */
final class SpriteScene {
    static final int LEVELS = 5;
    private static final ResourceLocation ATLAS = ResourceLocation.withDefaultNamespace("test");
    private final Random random = new Random(7);
    final int size;
    final int levels;
    final List<SpriteContents> contents = new ArrayList<>();
    final List<TextureAtlasSprite> sprites = new ArrayList<>();
    private final TextureAtlasSprite missing;
    final List<TextureAtlasSprite.Ticker> tickers = new ArrayList<>();
    final int[][] texels;
    private int shelfX;
    private int shelfY;
    private int shelfHeight;

    /** @param inMemory whether the atlas is in memory too, for the game's tickers to write */
    SpriteScene(int size, int levels, boolean inMemory) {
        this.size = size;
        this.levels = levels;
        texels = new int[levels][];
        // every atlas has one, or the game won't have it
        missing = place(contents(noise(16, 16), "{'animation': {}}", false), 0, 0);
        shelfX = 16;
        shelfHeight = 16;
        if (!inMemory) return;
        // texels no sprite covers, which nothing may write
        for (int level = 0; level < levels; level++) {
            texels[level] = random.ints((long) (size >> level) * (size >> level)).toArray();
        }
        upload(MemoryAtlas.of(texels, size), missing::uploadFirstFrame);
    }

    SpriteScene(int size) {
        this(size, LEVELS, true);
    }

    /** Sprites of every shape and order an animation comes in. */
    static SpriteScene everyKind() {
        return everyKind(LEVELS);
    }

    static SpriteScene everyKind(int levels) {
        SpriteScene scene = new SpriteScene(512, levels, true);
        scene.add(16, 128, "");
        scene.add(16, 128, "'frametime': 3");
        scene.add(16, 64, "'frames': [0, 1, 0, 2, 2, {'index': 1, 'time': 5}, 3], 'frametime': 2");
        for (int time : new int[] {1, 2, 3, 5, 7, 20, 49, 100, 300}) {
            scene.add(16, 64, "'interpolate': true, 'frametime': " + time);
        }
        scene.add(16, 64, "'interpolate': true, 'frames': [0, 0, 1, {'index': 3, 'time': 9}, 1, 1, 0], 'frametime': 4");
        // frames that aren't square, and rows of them
        scene.add(16, 96, "'width': 16, 'height': 32, 'interpolate': true, 'frametime': 6");
        scene.add(32, 64, "'width': 32, 'height': 16");
        scene.add(64, 32, "'width': 16, 'height': 16, 'interpolate': true, 'frametime': 11");
        scene.add(48, 48, "'width': 16, 'height': 16, 'frametime': 2");
        // fewer levels than the atlas, and sizes that don't halve evenly
        for (int[] frame : new int[][] {{1, 1}, {2, 8}, {4, 4}, {5, 3}, {24, 24}, {20, 12}, {33, 47}}) {
            for (String blend : List.of("", ", 'interpolate': true")) {
                scene.add(frame[0], frame[1] * 3,
                        "'width': " + frame[0] + ", 'height': " + frame[1] + ", 'frametime': 3" + blend);
            }
        }
        // wide enough for VulkanMod's other blend loop
        scene.add(64, 256, "'interpolate': true, 'frametime': 13");
        scene.add(64, 128, "'width': 32, 'height': 32, 'interpolate': true, 'frametime': 8");
        return scene;
    }

    /** A sprite of noise whose .mcmeta holds {@code animation}. */
    SpriteContents add(int width, int height, String animation) {
        return add(noise(width, height), "{'animation': {" + animation + "}}");
    }

    private NativeImage noise(int width, int height) {
        NativeImage image = new NativeImage(width, height, false);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) image.setPixelRGBA(x, y, random.nextInt());
        }
        return image;
    }

    SpriteContents add(NativeImage image, String metadata) {
        SpriteContents made = contents(image, metadata, false);
        add(made);
        return made;
    }

    /** A sprite whose contents are a mod's own class, which vanilla's ticker still animates. */
    void addModded(int width, int height, String animation) {
        add(contents(noise(width, height), "{'animation': {" + animation + "}}", true));
    }

    private SpriteContents contents(NativeImage image, String metadata, boolean modded) {
        try {
            var parsed = ResourceMetadata.fromJsonStream(
                    new ByteArrayInputStream(metadata.replace('\'', '"').getBytes(StandardCharsets.UTF_8)));
            var frame = parsed.getSection(AnimationMetadataSection.SERIALIZER).orElseThrow()
                    .calculateFrameSize(image.getWidth(), image.getHeight());
            SpriteContents made = modded ? new SpriteContents(ATLAS, frame, image, parsed) {}
                    : new SpriteContents(ATLAS, frame, image, parsed);
            made.increaseMipLevel(levels - 1);
            return made;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Places the sprite as the stitcher does, on a multiple of its smallest level's texel. */
    void add(SpriteContents made) {
        int step = 1 << levels - 1;
        int width = Math.ceilDiv(made.width(), step) * step;
        int height = Math.ceilDiv(made.height(), step) * step;
        if (shelfX + width > size) {
            shelfX = 0;
            shelfY += shelfHeight;
            shelfHeight = 0;
        }
        if (shelfY + height > size) throw new IllegalStateException("atlas full");
        place(made, shelfX, shelfY);
        shelfX += width;
        shelfHeight = Math.max(shelfHeight, height);
    }

    TextureAtlasSprite place(SpriteContents made, int x, int y) {
        contents.add(made);
        TextureAtlasSprite sprite = new TextureAtlasSprite(ATLAS, made, size, size, x, y) {};
        if (texels[0] != null) upload(MemoryAtlas.of(texels, size), sprite::uploadFirstFrame);
        sprites.add(sprite);
        TextureAtlasSprite.Ticker ticker = sprite.createTicker();
        if (ticker != null) tickers.add(ticker);
        return sprite;
    }

    /** What the game has of the atlas when it makes the image. */
    SpriteLoader.Preparations stitched() {
        Map<ResourceLocation, TextureAtlasSprite> regions = new HashMap<>();
        regions.put(MissingTextureAtlasSprite.getLocation(), missing);
        for (TextureAtlasSprite sprite : sprites.subList(1, sprites.size())) {
            regions.put(ResourceLocation.withDefaultNamespace("sprite" + regions.size()), sprite);
        }
        return new SpriteLoader.Preparations(size, size, levels - 1, missing, regions, null);
    }

    /** The first frames, as a stitch uploads them to {@code atlas}. */
    void stitch(VulkanImage atlas) {
        upload(atlas, () -> sprites.forEach(TextureAtlasSprite::uploadFirstFrame));
    }

    /** One tick of the game's own, into {@code atlas}. */
    void tick(VulkanImage atlas) {
        upload(atlas, () -> tickers.forEach(TextureAtlasSprite.Ticker::tickAndUpload));
    }

    void tick() {
        tick(MemoryAtlas.of(texels, size));
    }

    private static void upload(VulkanImage atlas, Runnable uploads) {
        VTextureSelector.bindTexture(0, atlas);
        SpriteUtil.setDoUpload(true);
        uploads.run();
        // it has no layout for VulkanMod to change at the end of the tick
        if (atlas instanceof MemoryAtlas) SpriteUtil.removeTransitionedLayout(atlas);
    }

    /** The sprites the GPU path takes. */
    List<AnimatedSprite> read() {
        try {
            VanillaTickers vanilla = new VanillaTickers();
            List<AnimatedSprite> read = new ArrayList<>();
            for (TextureAtlasSprite.Ticker ticker : tickers) {
                AnimatedSprite sprite = vanilla.read(ticker, levels);
                if (sprite != null) read.add(sprite);
            }
            return read;
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    /** The atlas as it is, but with other texels in every animated sprite, which the first batch must write. */
    int[][] scribbled(List<AnimatedSprite> sprites) {
        int[][] copy = copy(texels);
        for (AnimatedSprite sprite : sprites) {
            for (int level = 0; level < sprite.levels(); level++) {
                int across = size >> level;
                for (int y = 0; y < sprite.height() >> level; y++) {
                    int row = ((sprite.y() >> level) + y) * across + (sprite.x() >> level);
                    for (int x = 0; x < sprite.width() >> level; x++) copy[level][row + x] ^= 0x01010101;
                }
            }
        }
        return copy;
    }

    /** {@code around} with the places of the scene's sprites taken from {@code atlas}. */
    int[][] within(int[][] around, int[][] atlas) {
        int[][] copy = copy(around);
        for (TextureAtlasSprite sprite : sprites) {
            SpriteContents made = sprite.contents();
            for (int level = 0; level < AnimatedSprite.levels(made.width(), made.height(), levels); level++) {
                for (int y = 0; y < made.height() >> level; y++) {
                    int row = ((sprite.getY() >> level) + y) * (size >> level) + (sprite.getX() >> level);
                    System.arraycopy(atlas[level], row, copy[level], row, made.width() >> level);
                }
            }
        }
        return copy;
    }

    private static int[][] copy(int[][] texels) {
        int[][] copy = new int[texels.length][];
        for (int level = 0; level < copy.length; level++) copy[level] = texels[level].clone();
        return copy;
    }

    /** Gives the sprites the mip levels of {@code other}'s, which has the same. */
    void takeLevels(SpriteScene other) {
        for (int i = 0; i < contents.size(); i++) {
            for (int level = 1; level < levels; level++) {
                contents.get(i).byMipLevel[level].copyFrom(other.contents.get(i).byMipLevel[level]);
            }
        }
    }
}
