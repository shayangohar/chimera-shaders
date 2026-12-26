// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** A failed draw turns instancing off for the pack it failed under, and no longer. */
final class DemotionTest {
    private final Demotion demotion = new Demotion();
    private final Object broken = new Object();

    @Test
    void anotherPackGetsATryOfItsOwn() {
        assertFalse(demotion.holds(broken));
        assertTrue(demotion.failed(broken));
        assertTrue(demotion.holds(broken));
        assertTrue(demotion.holds(broken), "asked again at a level reload");
        assertFalse(demotion.holds(new Object()), "another pack, or this one loaded again");
    }

    @Test
    void eachLoadTellsOfItsFailureOnce() {
        assertTrue(demotion.failed(broken));
        assertFalse(demotion.failed(broken));
        Object next = new Object();
        assertTrue(demotion.failed(next));
        assertTrue(demotion.holds(next));
    }

    @Test
    void theSwitchForgivesAFailure() {
        demotion.failed(null);
        assertTrue(demotion.holds(null), "before there is a main pass");
        demotion.forgive();
        assertFalse(demotion.holds(null));
        demotion.failed(broken);
        demotion.forgive();
        assertFalse(demotion.holds(broken));
    }
}
