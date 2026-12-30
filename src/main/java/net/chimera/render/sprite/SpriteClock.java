// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import java.util.Arrays;

/**
 * An atlas's animation counters, moved as SpriteContents.Ticker moves its own. What a sprite shows depends on them
 * alone, so ticks between two batches cost one update and none is lost.
 */
final class SpriteClock {
    /** Never what {@link #state} gives: the atlas may show anything there. */
    private static final long UNKNOWN = Long.MIN_VALUE;

    private final SpriteLayout layout;
    private final int[] entry;
    private final int[] elapsed;
    /** What the last batch wrote for each sprite. */
    private final long[] shown;

    SpriteClock(SpriteLayout layout) {
        this.layout = layout;
        entry = new int[layout.sprites()];
        elapsed = new int[layout.sprites()];
        shown = new long[layout.sprites()];
        for (int i = 0; i < entry.length; i++) {
            entry[i] = layout.firstEntry[i] + layout.sprite(i).entry();
            elapsed[i] = layout.sprite(i).elapsed();
        }
        Arrays.fill(shown, UNKNOWN);
    }

    void tick() {
        for (int i = 0; i < entry.length; i++) {
            if (++elapsed[i] < layout.entryTicks[entry[i]]) continue;
            entry[i] = next(i);
            elapsed[i] = 0;
        }
    }

    private int next(int sprite) {
        int next = entry[sprite] + 1;
        return next == layout.firstEntry[sprite + 1] ? layout.firstEntry[sprite] : next;
    }

    /** Whether the sprite shows a mix of two frames; between two entries of one frame there is nothing to mix. */
    boolean blending(int sprite) {
        return elapsed[sprite] > 0 && layout.entryFractions[entry[sprite]] != null
                && currentTexel(sprite) != nextTexel(sprite);
    }

    int currentTexel(int sprite) {
        return layout.entryTexel[entry[sprite]];
    }

    int nextTexel(int sprite) {
        return layout.entryTexel[next(sprite)];
    }

    /** One word of the elapsed fraction of the entry's time: {@link SpriteLayout#FRACTION_WORDS}. */
    int fraction(int sprite, int word) {
        return layout.entryFractions[entry[sprite]][elapsed[sprite] * SpriteLayout.FRACTION_WORDS + word];
    }

    /** Whether the sprite shows something else than at the last call for it. */
    boolean changed(int sprite) {
        long state = state(sprite);
        if (state == shown[sprite]) return false;
        shown[sprite] = state;
        return true;
    }

    /** A blend by its entry and elapsed ticks, zero or more; a frame by its place, below zero. */
    private long state(int sprite) {
        return blending(sprite) ? (long) entry[sprite] << 32 | elapsed[sprite] : ~(long) currentTexel(sprite);
    }

    /** The entry shown, counted from the sprite's first. */
    int entry(int sprite) {
        return entry[sprite] - layout.firstEntry[sprite];
    }

    int elapsed(int sprite) {
        return elapsed[sprite];
    }
}
