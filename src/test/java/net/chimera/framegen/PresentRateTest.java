// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PresentRateTest {
    private static final long FRAME_NANOS = 10_000_000L;

    /** A hundred drawn frames a second, shown as {@code frames} at even presents and {@code everyOther} at odd. */
    private static PresentRate run(int presents, int frames, int everyOther) {
        PresentRate rate = new PresentRate();
        for (int present = 0; present <= presents; present++) {
            rate.present(present % 2 == 0 ? frames : everyOther, 5_000 + present * FRAME_NANOS);
        }
        return rate;
    }

    @Test
    void aSecondOfPresentsGivesBothRates() {
        PresentRate rate = run(100, 4, 4);
        assertEquals(100, rate.drawn());
        assertEquals(400, rate.shown(), "three generated frames beside each drawn one");
    }

    @Test
    void nothingIsSaidBeforeASecondHasPassed() {
        PresentRate rate = run(99, 4, 4);
        assertEquals(0, rate.drawn());
        assertEquals(0, rate.shown());
    }

    @Test
    void framesThatCameAloneCountOnce() {
        PresentRate rate = run(100, 4, 1);
        assertEquals(100, rate.drawn());
        assertEquals(250, rate.shown(), "half the frames with three generated, half alone");
    }
}
