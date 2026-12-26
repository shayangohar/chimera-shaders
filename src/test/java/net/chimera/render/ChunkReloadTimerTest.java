// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ChunkReloadTimerTest {
    private static final long MS = 1_000_000L;

    @Test
    void aReloadEndsWithItsLastWorkAndIsReportedOnce() {
        ChunkReloadTimer timer = new ChunkReloadTimer();
        Object grid = new Object();
        assertNull(timer.frame(0, grid, 0, 0, 0, 0));
        assertNull(timer.frame(900 * MS, grid, 0, 0, 0, 0), "the level is still arriving");
        assertNull(timer.frame(1000 * MS, grid, 10, 4, 2 << 20, 6));
        assertNull(timer.frame(1400 * MS, grid, 0, 0, 0, 3), "sections wait");
        assertNull(timer.frame(2000 * MS, grid, 0, 6, 1 << 20, 0));
        assertNull(timer.frame(2400 * MS, grid, 0, 0, 0, 0), "a delayed rebuild may follow");
        assertEquals("10 sections built, 10 uploaded (3 MB) in 2.00 s", timer.frame(2600 * MS, grid, 0, 0, 0, 0));
        assertNull(timer.frame(9000 * MS, grid, 5, 5, 0, 0), "later work is no reload");
        Object next = new Object();
        assertNull(timer.frame(9100 * MS, next, 0, 0, 0, 1));
        assertNull(timer.frame(9350 * MS, next, 2, 2, 0, 0));
        assertEquals("2 sections built, 2 uploaded (0 MB) in 0.25 s", timer.frame(9900 * MS, next, 0, 0, 0, 0));
    }

    @Test
    void aReloadRunsUntilItIsQuietAndNotForEver() {
        ChunkReloadTimer timer = new ChunkReloadTimer();
        timer.frame(0, null, 0, 0, 0, 0);
        assertFalse(timer.runs(), "no level");
        Object grid = new Object();
        timer.frame(0, grid, 0, 0, 0, 0);
        assertTrue(timer.runs());
        timer.frame(300 * MS, grid, 10, 10, 0, 0);
        assertTrue(timer.runs());
        timer.frame(900 * MS, grid, 0, 0, 0, 0);
        assertFalse(timer.runs());
        timer.frame(1000 * MS, grid, 5, 5, 0, 0);
        assertFalse(timer.runs(), "blocks that change are no reload");
        // blocks that change all the time
        Object next = new Object();
        for (int at = 1000; at < 30_000; at += 50) {
            timer.frame(at * MS, next, 1, 1, 0, 0);
            assertTrue(timer.runs());
        }
        timer.frame(31_100 * MS, next, 1, 1, 0, 0);
        assertFalse(timer.runs());
    }
}
