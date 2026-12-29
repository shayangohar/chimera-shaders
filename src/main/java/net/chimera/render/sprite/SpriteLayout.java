// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;

import java.nio.IntBuffer;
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
        for (int i = 0; i < count; i++) firstEntry[i + 1] = firstEntry[i] + sprites.get(i).frames().length;
        entryTexel = new int[firstEntry[count]];
        entryTicks = new int[firstEntry[count]];
        entryFractions = new int[firstEntry[count]][];
        int next = 1;
        for (int i = 0; i < count; i++) next = placeFrames(i, next);
        jobs = placeFractions(next);
        jobWords = SpriteShader.HEADER_WORDS + sprites.stream().mapToInt(AnimatedSprite::jobWords).sum();
    }

    private int placeFrames(int sprite, int next) {
        AnimatedSprite source = sprites.get(sprite);
        int texels = source.texels();
        Int2IntOpenHashMap placed = new Int2IntOpenHashMap();
        for (int i = 0; i < source.frames().length; i++) {
            int entry = firstEntry[sprite] + i;
            entryTicks[entry] = source.times()[i];
            int frame = source.frames()[i];
            if (!placed.containsKey(frame)) {
                placed.put(frame, next);
                next = Math.addExact(next, texels);
            }
            entryTexel[entry] = placed.get(frame);
        }
        return next;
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

    /** Writes the frames and rounding bits. */
    void fill(IntBuffer words) {
        words.put(0, jobs);
        for (int i = 0; i < sprites.size(); i++) {
            AnimatedSprite sprite = sprites.get(i);
            int levelStart = 0;
            for (int level = 0; level < sprite.levels(); level++) {
                fillLevel(words, i, level, levelStart);
                levelStart += (sprite.width() >> level) * (sprite.height() >> level);
            }
        }
        for (var bits : rounding.long2IntEntrySet()) {
            int time = (int) bits.getLongKey();
            int[] set = new int[SpriteShader.roundingWords(time)];
            SpriteShader.roundingBits((int) (bits.getLongKey() >>> 32), time, set, 0);
            words.put(bits.getIntValue(), set);
        }
    }

    private void fillLevel(IntBuffer words, int index, int level, int levelStart) {
        AnimatedSprite sprite = sprites.get(index);
        int[] texels = sprite.images()[level].getPixelsRGBA();
        int stride = sprite.images()[level].getWidth();
        int width = sprite.width() >> level;
        for (int i = 0; i < sprite.frames().length; i++) {
            int frame = sprite.frames()[i];
            int from = frameY(sprite, frame, level) * stride + frameX(sprite, frame, level);
            int to = entryTexel[firstEntry[index] + i] + levelStart;
            for (int row = 0; row < sprite.height() >> level; row++) {
                words.put(to + row * width, texels, from + row * stride, width);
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
