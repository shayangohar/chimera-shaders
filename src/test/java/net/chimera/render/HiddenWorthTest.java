// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Leaving terrain out is tried only where several tests agree that it may pay, and a view near the line stays. */
final class HiddenWorthTest {
    private static final int NEEDED = 60_000;

    @Test
    void whereLittleIsHiddenOneFrameIsTestedThenTheRestAreNot() {
        HiddenWorth worth = new HiddenWorth();
        for (int look = 0; look < 3; look++) {
            assertTrue(worth.looks());
            int waited = 0;
            // the finding comes back two frames on
            for (int frame = 0; frame < HiddenWorth.REST_FRAMES; frame++) {
                if (frame == 2) worth.found(1000, NEEDED);
                if (!worth.looks()) waited++;
            }
            assertEquals(HiddenWorth.REST_FRAMES, waited);
            assertFalse(worth.worth());
        }
    }

    @Test
    void itTakesSeveralFindingsEitherWay() {
        HiddenWorth worth = new HiddenWorth();
        assertTrue(worth.looks());
        for (int i = 1; i <= HiddenWorth.AGREEING; i++) {
            assertFalse(worth.worth());
            worth.found(NEEDED, NEEDED);
            if (i < HiddenWorth.AGREEING) assertTrue(worth.looks(), "the next look comes at once");
        }
        assertTrue(worth.worth());
        assertFalse(worth.looks(), "frames that leave terrain out tell enough");
        for (int i = 1; i < HiddenWorth.AGREEING; i++) worth.found(0, NEEDED);
        worth.found(NEEDED, NEEDED);
        worth.found(0, NEEDED);
        assertTrue(worth.worth(), "they were not in a row");
        for (int i = 1; i < HiddenWorth.AGREEING; i++) worth.found(0, NEEDED);
        assertFalse(worth.worth());
        assertFalse(worth.looks());
    }

    @Test
    void aViewNearTheLineKeepsToWhatItDoes() {
        HiddenWorth off = new HiddenWorth();
        HiddenWorth on = new HiddenWorth();
        for (int i = 0; i < HiddenWorth.AGREEING; i++) on.found(NEEDED, NEEDED);
        for (int i = 0; i < 200; i++) {
            int hidden = NEEDED - 1 - i % 2 * NEEDED / 4;
            off.found(hidden, NEEDED);
            on.found(hidden, NEEDED);
            assertFalse(off.worth());
            assertTrue(on.worth());
        }
        on.restart();
        assertFalse(on.worth());
        assertTrue(on.looks());
    }

    /** How much there is to gain has to be known where nothing is left out yet, too. */
    @Test
    void whatTheLastTestsAgreeOnIsKeptUpToDate() {
        HiddenWorth worth = new HiddenWorth();
        for (int i = 0; i < HiddenWorth.AGREEING; i++) worth.found(NEEDED + i, NEEDED);
        assertEquals(NEEDED, worth.hidden());
        int looks = 0;
        for (int i = 0; i < 4 * (HiddenWorth.REST_FRAMES + 1); i++) if (worth.looks()) looks++;
        assertEquals(4, looks);
        for (int i = 1; i < HiddenWorth.AGREEING; i++) worth.found(5 * NEEDED, NEEDED);
        assertEquals(NEEDED + 2, worth.hidden(), "a glance");
        worth.found(4 * NEEDED, NEEDED);
        assertEquals(4 * NEEDED, worth.hidden());
        worth.restart();
        assertEquals(0, worth.hidden());
    }
}
