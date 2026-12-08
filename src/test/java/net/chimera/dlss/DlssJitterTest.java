// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DLSS's jitter sequence. */
final class DlssJitterTest {
    /** The guide's phase counts at 2560 wide: DLAA 8, Quality 18, Balanced 24, Performance 32, Ultra 72. */
    @Test
    void phasesFollowTheScale() {
        assertEquals(8, DlssJitter.phases(2560, 2560));
        assertEquals(18, DlssJitter.phases(2560, 1707));
        assertEquals(24, DlssJitter.phases(2560, 1485));
        assertEquals(32, DlssJitter.phases(2560, 1280));
        assertEquals(72, DlssJitter.phases(2560, 853));
    }

    @Test
    void offsetsCoverThePixelOnceACycle() {
        for (int phases : new int[] {8, 18, 32, 72}) {
            Set<String> seen = new HashSet<>();
            double sumX = 0;
            double sumY = 0;
            for (int index = 0; index < phases; index++) {
                float[] offset = DlssJitter.offset(index, phases);
                assertTrue(offset[0] > -0.5F && offset[0] < 0.5F && offset[1] > -0.5F && offset[1] < 0.5F,
                        phases + " phases, frame " + index);
                assertTrue(seen.add(offset[0] + "," + offset[1]), "repeats within a cycle at frame " + index);
                sumX += offset[0];
                sumY += offset[1];
            }
            assertEquals(0.0, sumX / phases, 0.1, phases + " phases centre x");
            assertEquals(0.0, sumY / phases, 0.1, phases + " phases centre y");
            assertArrayEquals(DlssJitter.offset(0, phases), DlssJitter.offset(phases, phases));
            assertArrayEquals(DlssJitter.offset(phases - 1, phases), DlssJitter.offset(-1, phases));
        }
    }

    /** Two clip units span the render size; signs carry over, as DlssConventionTest settled. */
    @Test
    void clipUnitsSpanTheRenderSize() {
        assertArrayEquals(new float[] {2 * 0.25F / 1280, 2 * -0.5F / 720},
                DlssJitter.clipUnits(new float[] {0.25F, -0.5F}, 1280, 720));
    }

    @Test
    void haltonStartsAsTheSequenceDoes() {
        assertEquals(0.5, DlssJitter.halton(1, 2));
        assertEquals(0.25, DlssJitter.halton(2, 2));
        assertEquals(0.75, DlssJitter.halton(3, 2));
        assertEquals(1.0 / 3, DlssJitter.halton(1, 3), 1e-12);
        assertEquals(2.0 / 3, DlssJitter.halton(2, 3), 1e-12);
        assertEquals(1.0 / 9, DlssJitter.halton(3, 3), 1e-12);
    }
}
