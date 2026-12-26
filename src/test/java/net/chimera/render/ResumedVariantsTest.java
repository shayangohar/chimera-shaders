// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Terrain breaks the main pass only once frames like the next have had every variant they need. */
final class ResumedVariantsTest {
    private Object pass = "host";

    @BeforeEach
    void startOver() {
        ResumedVariants.beginFrame(false, pass);
    }

    private void draw(int frames, boolean terrain) {
        for (int i = 0; i < frames; i++) {
            ResumedVariants.beginFrame(true, pass);
            if (terrain) ResumedVariants.drawsTerrain();
        }
        ResumedVariants.beginFrame(true, pass);
    }

    @Test
    void aMenuTellsNothing() {
        draw(10 * ResumedVariants.SETTLED_FRAMES, false);
        assertFalse(ResumedVariants.settled());
        draw(ResumedVariants.SETTLED_FRAMES - 1, true);
        assertFalse(ResumedVariants.settled());
        draw(1, true);
        assertTrue(ResumedVariants.settled());
        draw(100, false);
        assertTrue(ResumedVariants.settled(), "a menu undoes nothing either");
    }

    @Test
    void anotherMainPassNeedsItsOwn() {
        draw(ResumedVariants.SETTLED_FRAMES, true);
        assertTrue(ResumedVariants.settled());
        pass = "pack";
        ResumedVariants.beginFrame(true, pass);
        assertFalse(ResumedVariants.settled(), "from its first frame on");
        draw(ResumedVariants.SETTLED_FRAMES, true);
        assertTrue(ResumedVariants.settled());
    }
}
