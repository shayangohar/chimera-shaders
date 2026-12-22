// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Draws may hold a frame for a part's program only around a load, and only so long. */
final class LoadWaitTest {
    private static final long FRAME = 2_500_000L;
    private final LoadWait wait = new LoadWait();
    private long now = Long.MAX_VALUE - LoadWait.SETTLE_NANOS / 2;

    /** Frames for {@code nanos}, at 400 FPS. */
    private void play(long nanos, boolean loadingScreen) {
        for (long end = now + nanos; now - end < 0; now += FRAME) wait.count(loadingScreen, now);
    }

    @Test
    void nothingWaitsInPlay() {
        assertEquals(0, wait.remaining());
        play(FRAME, false);
        assertEquals(0, wait.remaining());
    }

    @Test
    void partsThatArriveSoonAfterAPackMayWait() {
        wait.begin();
        // a pack can load in the menu, long before a level draws
        now += 10 * LoadWait.SETTLE_NANOS;
        play(LoadWait.SETTLE_NANOS, false);
        assertEquals(LoadWait.LIMIT_NANOS, wait.remaining(), "however many frames that is");
        play(FRAME, false);
        assertEquals(0, wait.remaining(), "later parts come into view in play");
    }

    @Test
    void aLoadingScreenKeepsTheLoadOpen() {
        play(10 * LoadWait.SETTLE_NANOS, true);
        assertEquals(LoadWait.LIMIT_NANOS, wait.remaining());
        play(LoadWait.SETTLE_NANOS + FRAME, false);
        assertEquals(0, wait.remaining());
    }

    @Test
    void waitingForSomePartsLeavesTheRestTheirTime() {
        wait.begin();
        play(FRAME, false);
        long waited = LoadWait.SETTLE_NANOS + 1;
        wait.spend(waited);
        now += waited;
        play(LoadWait.SETTLE_NANOS - 2 * FRAME, false);
        assertEquals(LoadWait.LIMIT_NANOS - waited, wait.remaining());
    }

    @Test
    void waitsCountTowardsOneLimitForEachLoad() {
        wait.begin();
        wait.spend(LoadWait.LIMIT_NANOS - 1);
        assertEquals(1, wait.remaining());
        wait.spend(LoadWait.LIMIT_NANOS);
        assertEquals(0, wait.remaining());
        play(5 * FRAME, true);
        assertEquals(LoadWait.LIMIT_NANOS, wait.remaining(), "another world is another load");
        wait.spend(LoadWait.LIMIT_NANOS);
        play(5 * FRAME, true);
        assertEquals(0, wait.remaining(), "the same screen is the same load");
    }
}
