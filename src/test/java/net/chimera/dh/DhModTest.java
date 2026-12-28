// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DhModTest {
    /** What the JVM throws where an event or a method of the API has gone. */
    @Test
    void aVersionWithoutWhatIsNeededIsLeftAlone() {
        DhMod.start(() -> {
            throw new NoClassDefFoundError("com/seibel/distanthorizons/api/methods/events/Gone");
        });
        assertFalse(DhMod.running());
        assertEquals(DhMod.Refusal.INCOMPLETE, DhMod.refusal(), "which the settings page says");
        DhMod.start(() -> { });
        assertTrue(DhMod.running());
    }
}
