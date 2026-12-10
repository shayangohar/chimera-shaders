// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Flywheel is offered the backend only while it can draw, the switch is on and no draw has failed. */
final class FlywheelBackendTest {
    @Test
    void theBackendIsOnOfferOnlyWhileEverythingHolds() {
        assertTrue(FlywheelBackend.supported(true, true, false));
        assertFalse(FlywheelBackend.supported(true, false, false), "the switch is off");
        assertFalse(FlywheelBackend.supported(true, true, true), "a draw failed");
        assertFalse(FlywheelBackend.supported(false, true, false), "nothing can draw");
    }

    @Test
    void flywheelIsAbsentOutsideTheGame() {
        assertFalse(FlywheelMod.installed());
    }
}
