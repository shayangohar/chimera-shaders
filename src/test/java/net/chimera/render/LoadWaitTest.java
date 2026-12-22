// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Draws may hold a frame for a part's program only around a load, and only so long. */
final class LoadWaitTest {
    private final LoadWait wait = new LoadWait();

    private void frames(int count, boolean loadingScreen) {
        for (int i = 0; i < count; i++) wait.count(loadingScreen);
    }

    @Test
    void nothingWaitsInPlay() {
        assertEquals(0, wait.remaining());
        frames(1, false);
        assertEquals(0, wait.remaining());
    }

    @Test
    void theFirstFramesOfAPackMayWait() {
        wait.begin();
        frames(LoadWait.FRAMES - 1, false);
        assertEquals(LoadWait.LIMIT_NANOS, wait.remaining());
        frames(1, false);
        assertEquals(0, wait.remaining(), "later parts come into view in play");
    }

    @Test
    void aLoadingScreenKeepsTheLoadOpen() {
        frames(10 * LoadWait.FRAMES, true);
        assertEquals(LoadWait.LIMIT_NANOS, wait.remaining());
        frames(LoadWait.FRAMES, false);
        assertEquals(0, wait.remaining());
    }

    @Test
    void waitsCountTowardsOneLimitForEachLoad() {
        wait.begin();
        wait.spend(LoadWait.LIMIT_NANOS - 1);
        assertEquals(1, wait.remaining());
        wait.spend(LoadWait.LIMIT_NANOS);
        assertEquals(0, wait.remaining());
        frames(5, true);
        assertEquals(LoadWait.LIMIT_NANOS, wait.remaining(), "another world is another load");
        wait.spend(LoadWait.LIMIT_NANOS);
        frames(5, true);
        assertEquals(0, wait.remaining(), "the same screen is the same load");
    }
}
