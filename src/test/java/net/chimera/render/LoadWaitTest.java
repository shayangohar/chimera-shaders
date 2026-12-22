// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Draws may hold a frame for a part's program only around a load, and only so long. */
final class LoadWaitTest {
    private static final long FRAME = 2_500_000L;
    private boolean on = true;
    private final LoadWait wait = new LoadWait(() -> on);
    private long now = Long.MAX_VALUE - LoadWait.SETTLE_NANOS / 2;

    /** Frames for {@code nanos}, at 400 FPS. */
    private void play(long nanos, boolean loadingScreen) {
        for (long end = now + nanos; now - end < 0; now += FRAME) wait.frame(loadingScreen, now);
    }

    @Test
    void nothingWaitsInPlay() {
        assertEquals(0, wait.left());
        play(FRAME, false);
        assertEquals(0, wait.left());
    }

    @Test
    void partsThatArriveSoonAfterAPackMayWait() {
        wait.begin();
        // a pack can load in the menu, long before a level draws
        now += 10 * LoadWait.SETTLE_NANOS;
        play(LoadWait.SETTLE_NANOS, false);
        assertEquals(LoadWait.LIMIT_NANOS, wait.left(), "however many frames that is");
        play(FRAME, false);
        assertEquals(0, wait.left(), "later parts come into view in play");
    }

    @Test
    void aLoadingScreenKeepsTheLoadOpen() {
        play(10 * LoadWait.SETTLE_NANOS, true);
        assertEquals(LoadWait.LIMIT_NANOS, wait.left());
        play(LoadWait.SETTLE_NANOS + FRAME, false);
        assertEquals(0, wait.left());
    }

    @Test
    void waitingForSomePartsLeavesTheRestTheirTime() {
        wait.begin();
        play(FRAME, false);
        long waited = LoadWait.SETTLE_NANOS + 1;
        wait.spent(waited);
        now += waited;
        play(LoadWait.SETTLE_NANOS - 2 * FRAME, false);
        assertEquals(LoadWait.LIMIT_NANOS - waited, wait.left());
    }

    @Test
    void waitsCountTowardsOneLimitForEachLoad() {
        wait.begin();
        wait.spent(LoadWait.LIMIT_NANOS - 1);
        assertEquals(1, wait.left());
        wait.spent(LoadWait.LIMIT_NANOS);
        assertEquals(0, wait.left());
        play(5 * FRAME, true);
        assertEquals(LoadWait.LIMIT_NANOS, wait.left(), "another world is another load");
        wait.spent(LoadWait.LIMIT_NANOS);
        play(5 * FRAME, true);
        assertEquals(0, wait.left(), "the same screen is the same load");
    }

    @Test
    void theOptionTurnsWaitingOff() {
        wait.begin();
        on = false;
        assertEquals(0, wait.left());
    }
}
