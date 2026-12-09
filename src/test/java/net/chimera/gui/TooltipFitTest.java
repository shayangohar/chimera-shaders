// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** VulkanMod's tooltips stay on screen: 10 px lines inside a 3 px border, 2 px clear of the edge. */
final class TooltipFitTest {
    @Test
    void aShortTooltipStaysWhereVulkanModPutsIt() {
        assertEquals(58, TooltipFit.top(58, 4, 480));
        assertEquals(190, TooltipFit.top(190, 4, 240), "ends exactly at the margin");
    }

    @Test
    void aLongTooltipRisesToEndAboveTheBottom() {
        // the strip below the list on a 240 px tall screen starts at 190 and leaves room for 4 lines
        assertEquals(240 - 2 - 3 - 7 * 10, TooltipFit.top(190, 7, 240));
    }

    @Test
    void aTooltipTallerThanTheScreenStartsAtTheTop() {
        assertEquals(5, TooltipFit.top(190, 40, 240));
    }
}
