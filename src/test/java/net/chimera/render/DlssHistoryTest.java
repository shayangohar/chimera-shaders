// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When DLSS keeps its history and when it starts afresh. */
final class DlssHistoryTest {
    @Test
    void keepsItThroughSteadyFrames() {
        DlssHistory history = new DlssHistory();
        assertTrue(history.restarts(1, false, 0, false, 0.0), "the first frame has no history");
        assertFalse(history.restarts(2, false, 0, false, 0.2));
        assertFalse(history.restarts(3, false, 0, false, DlssHistory.CUT_DISTANCE));
    }

    @Test
    void eachCutRestarts() {
        assertTrue(steady().restarts(11, true, 0, false, 0.0), "a new DLSS instance");
        assertTrue(steady().restarts(12, false, 0, false, 0.0), "a frame DLSS skipped");
        assertTrue(steady().restarts(11, false, 1, false, 0.0), "the camera's history restarted");
        assertTrue(steady().restarts(11, false, 0, true, 0.0), "a switch to third person");
        assertTrue(steady().restarts(11, false, 0, false, DlssHistory.CUT_DISTANCE + 0.01), "a teleport");
    }

    @Test
    void aCutIsOneFrame() {
        DlssHistory history = steady();
        assertTrue(history.restarts(11, false, 0, true, 0.0));
        assertFalse(history.restarts(12, false, 0, true, 0.0), "third person keeps its history once in it");
    }

    /** A history that has kept going through frame 10. */
    private static DlssHistory steady() {
        DlssHistory history = new DlssHistory();
        history.restarts(9, false, 0, false, 0.0);
        history.restarts(10, false, 0, false, 0.0);
        return history;
    }
}
