// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Terrain is left out only where several tests agree that it pays, and a view near the line does not flip. */
final class HiddenWorthTest {
    private static final int NEEDED = 60_000;

    @Test
    void whereLittleIsHiddenOneFrameIsTestedThenTheRestAreNot() {
        HiddenWorth worth = new HiddenWorth();
        for (int look = 0; look < 3; look++) {
            assertTrue(worth.tests());
            int waited = 0;
            // the finding comes back two frames on
            for (int frame = 0; frame < HiddenWorth.REST_FRAMES; frame++) {
                if (frame == 2) worth.found(1000, NEEDED);
                if (!worth.tests()) waited++;
            }
            assertEquals(HiddenWorth.REST_FRAMES, waited);
            assertFalse(worth.worth());
        }
    }

    @Test
    void itTakesSeveralFindingsEitherWay() {
        HiddenWorth worth = new HiddenWorth();
        assertTrue(worth.tests());
        for (int i = 1; i <= HiddenWorth.AGREEING; i++) {
            assertFalse(worth.worth());
            worth.found(NEEDED, NEEDED);
            assertTrue(worth.tests(), "the next look comes at once");
        }
        assertTrue(worth.worth());
        for (int i = 1; i < HiddenWorth.AGREEING; i++) worth.found(0, NEEDED);
        worth.found(NEEDED, NEEDED);
        worth.found(0, NEEDED);
        assertTrue(worth.worth(), "they were not in a row");
        for (int i = 1; i < HiddenWorth.AGREEING; i++) worth.found(0, NEEDED);
        assertFalse(worth.worth());
        assertFalse(worth.tests());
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
        assertTrue(on.tests());
    }
}
