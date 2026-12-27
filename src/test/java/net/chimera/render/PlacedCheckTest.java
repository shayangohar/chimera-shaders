// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.PlacedCheck.Findings;
import net.chimera.render.PlacedCheck.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.Semaphore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Terrain is left out only on a pack program's word that is both proven and recent. */
final class PlacedCheckTest {
    private final Findings findings = new Findings();

    private void clean(int frames) {
        for (int i = 0; i < frames; i++) {
            findings.frame();
            findings.found(findings.step(), 1000, 0);
        }
    }

    @Test
    void aProgramIsAllowedAfterManyCleanFrames() {
        clean(Findings.CLEAN_FRAMES - 1);
        assertEquals(Verdict.UNKNOWN, findings.verdict());
        assertFalse(findings.fresh());
        findings.found(0, 0, 0);
        assertEquals(Verdict.UNKNOWN, findings.verdict(), "nothing was compared");
        clean(1);
        assertEquals(Verdict.ALLOWED, findings.verdict());
        assertTrue(findings.fresh());
    }

    @Test
    void anOldWordIsNotEnough() {
        clean(Findings.CLEAN_FRAMES);
        for (int i = 1; i < PlacedCheck.FRESH_FRAMES; i++) {
            findings.frame();
            assertTrue(findings.fresh(), "results come some frames late");
        }
        findings.frame();
        assertFalse(findings.fresh());
        assertEquals(Verdict.ALLOWED, findings.verdict(), "one more clean frame is all it takes");
        clean(1);
        assertTrue(findings.fresh());
    }

    @Test
    void aProgramThatSwaysFurtherGetsLargerBoxesAndThenIsRefused() {
        clean(Findings.CLEAN_FRAMES);
        float margin = findings.margin();
        findings.found(0, 1000, 1);
        assertEquals(Verdict.UNKNOWN, findings.verdict());
        assertFalse(findings.fresh());
        assertTrue(findings.margin() > margin);
        findings.found(0, 1000, 1);
        assertEquals(Verdict.UNKNOWN, findings.verdict(), "measured before the boxes grew");
        clean(Findings.CLEAN_FRAMES);
        assertEquals(Verdict.ALLOWED, findings.verdict());
        findings.found(1, 1000, 2);
        assertEquals(Verdict.REFUSED, findings.verdict());
        clean(100);
        assertEquals(Verdict.REFUSED, findings.verdict(), "for good");
    }

    @Test
    @Timeout(10)
    void whatWasBuiltForItGoesWithIt() throws InterruptedException {
        Semaphore compiled = new Semaphore(0);
        LaneVariants variants = new LaneVariants(variant -> {
            compiled.release();
            return () -> null;
        }, new LoadWait(() -> false));
        variants.start("a build", null);
        compiled.acquire();
        new PlacedCheck("gbuffers_terrain", variants).cleanUp();
        variants.start("a build", null);
        compiled.acquire();
    }
}
