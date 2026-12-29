// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import com.mojang.blaze3d.platform.NativeImage;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;
import net.chimera.mixin.ChimeraNativeImageAccessor;
import org.lwjgl.system.MemoryUtil;

import java.util.List;

/**
 * Where an atlas's animations lie in their buffer, in 32-bit words, a texel each. After a word that says where the
 * jobs start come the frames in use, each with its mip levels end to end, then the blends' rounding bits, and last a
 * batch's jobs, which {@link #fill} doesn't write.
 */
final class SpriteLayout {
    /** Words of a fraction of a frame's time: elapsed and time in lowest terms, and its rounding bits' place. */
    static final int FRACTION_WORDS = 3;

    private final List<AnimatedSprite> sprites;
    private final Long2IntLinkedOpenHashMap rounding = new Long2IntLinkedOpenHashMap();
    /** Each sprite's first entry in the arrays by entry, and their end. */
    final int[] firstEntry;
    /** Each sprite's first frame. */
    private final int[] firstFrame;
    /** The frame each entry shows. */
    final int[] entryTexel;
    final int[] entryTicks;
    /** By elapsed ticks, the fractions of a blended entry's time; null for one that doesn't blend. */
    final int[][] entryFractions;
    /** Where a batch's jobs start: after the words {@link #fill} writes. */
    final int jobs;
    /** Words the jobs take when every sprite changes. */
    final int jobWords;

    SpriteLayout(List<AnimatedSprite> sprites) {
        this.sprites = List.copyOf(sprites);
        int count = sprites.size();
        firstEntry = new int[count + 1];
        for (int i = 0; i < count; i++) firstEntry[i + 1] = firstEntry[i] + sprites.get(i).entries().length;
        firstFrame = new int[count];
        entryTexel = new int[firstEntry[count]];
        entryTicks = new int[firstEntry[count]];
        entryFractions = new int[firstEntry[count]][];
        int next = 1;
        for (int i = 0; i < count; i++) next = placeFrames(i, next);
        jobs = placeFractions(next);
        jobWords = SpriteShader.HEADER_WORDS + sprites.stream().mapToInt(AnimatedSprite::jobWords).sum();
    }

    private int placeFrames(int index, int next) {
        AnimatedSprite sprite = sprites.get(index);
        firstFrame[index] = next;
        for (int i = 0; i < sprite.entries().length; i++) {
            entryTicks[firstEntry[index] + i] = sprite.times()[i];
            entryTexel[firstEntry[index] + i] = next + sprite.entries()[i] * sprite.texels();
        }
        return Math.addExact(next, Math.multiplyExact(sprite.frames().length, sprite.texels()));
    }

    /** Gives each blended entry the fractions of its time, which entries of one time share. */
    private int placeFractions(int next) {
        Int2ObjectOpenHashMap<int[]> byTime = new Int2ObjectOpenHashMap<>();
        for (int i = 0; i < sprites.size(); i++) {
            if (!sprites.get(i).interpolated()) continue;
            for (int entry = firstEntry[i]; entry < firstEntry[i + 1]; entry++) {
                int time = entryTicks[entry];
                int[] fractions = byTime.get(time);
                if (fractions == null) {
                    fractions = new int[time * FRACTION_WORDS];
                    next = placeFractions(time, fractions, next);
                    byTime.put(time, fractions);
                }
                entryFractions[entry] = fractions;
            }
        }
        return next;
    }

    private int placeFractions(int time, int[] fractions, int next) {
        for (int elapsed = 1; elapsed < time; elapsed++) {
            int divisor = gcd(elapsed, time);
            int part = elapsed / divisor;
            int whole = time / divisor;
            long key = (long) part << 32 | whole;
            if (!rounding.containsKey(key)) {
                rounding.put(key, next);
                next = Math.addExact(next, SpriteShader.roundingWords(whole));
            }
            fractions[elapsed * FRACTION_WORDS] = part;
            fractions[elapsed * FRACTION_WORDS + 1] = whole;
            fractions[elapsed * FRACTION_WORDS + 2] = rounding.get(key);
        }
        return next;
    }

    private static int gcd(int a, int b) {
        return b == 0 ? a : gcd(b, a % b);
    }

    int sprites() {
        return sprites.size();
    }

    AnimatedSprite sprite(int index) {
        return sprites.get(index);
    }

    long bytes() {
        return ((long) jobs + jobWords) * Integer.BYTES;
    }

    /** Writes the frames and rounding bits from {@code address} on. */
    void fill(long address) {
        MemoryUtil.memPutInt(address, jobs);
        for (int i = 0; i < sprites.size(); i++) {
            AnimatedSprite sprite = sprites.get(i);
            long first = address + (long) firstFrame[i] * Integer.BYTES;
            for (int level = 0; level < sprite.levels(); level++) {
                fillLevel(sprite, level, first);
                first += (long) (sprite.width() >> level) * (sprite.height() >> level) * Integer.BYTES;
            }
        }
        for (var bits : rounding.long2IntEntrySet()) {
            int time = (int) bits.getLongKey();
            int[] set = new int[SpriteShader.roundingWords(time)];
            SpriteShader.roundingBits((int) (bits.getLongKey() >>> 32), time, set, 0);
            MemoryUtil.memIntBuffer(address + (long) bits.getIntValue() * Integer.BYTES, set.length).put(set);
        }
    }

    /** One level of each frame, the first of them at {@code target}. */
    private static void fillLevel(AnimatedSprite sprite, int level, long target) {
        NativeImage image = sprite.images()[level];
        long pixels = ((ChimeraNativeImageAccessor) (Object) image).chimera$pixels();
        if (pixels == 0) throw new IllegalStateException("a sprite's image is closed");
        long stride = (long) image.getWidth() * Integer.BYTES;
        long row = (long) (sprite.width() >> level) * Integer.BYTES;
        int rows = sprite.height() >> level;
        long frameBytes = (long) sprite.texels() * Integer.BYTES;
        for (int i = 0; i < sprite.frames().length; i++) {
            int frame = sprite.frames()[i];
            long from = pixels + frameY(sprite, frame, level) * stride
                    + (long) frameX(sprite, frame, level) * Integer.BYTES;
            long to = target + i * frameBytes;
            if (stride == row) {
                MemoryUtil.memCopy(from, to, row * rows);
            } else {
                for (int y = 0; y < rows; y++) MemoryUtil.memCopy(from + y * stride, to + y * row, row);
            }
        }
    }

    /** Where a frame starts in the image of a level, as SpriteContents.upload places it. */
    static int frameX(AnimatedSprite sprite, int frame, int level) {
        return frame % sprite.columns() * sprite.width() >> level;
    }

    static int frameY(AnimatedSprite sprite, int frame, int level) {
        return frame / sprite.columns() * sprite.height() >> level;
    }
}
