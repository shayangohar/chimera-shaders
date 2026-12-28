// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** At hundreds of frames a second, handing one to the display is work like any other unless it blocks. */
final class FrameWaitsTest {
    @Test
    void onlyWhatBlocksIsWaiting() {
        FrameWaits.take(0, 0);
        assertEquals(0, FrameWaits.take(0, 140_000));
        assertEquals(3_000_000, FrameWaits.take(1_000_000, 2_500_000));
        FrameWaits.limited(7_000_000);
        assertEquals(7_000_000, FrameWaits.take(0, 0));
        assertEquals(0, FrameWaits.take(0, 0));
    }
}
