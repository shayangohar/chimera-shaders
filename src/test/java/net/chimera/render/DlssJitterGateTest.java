// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The world jitters only while DLSS upscales its frames. */
final class DlssJitterGateTest {
    @Test
    void jittersWhileDlssUpscales() {
        DlssJitterGate gate = new DlssJitterGate();
        for (int frame = 0; frame < 3; frame++) {
            assertTrue(gate.beginFrame(true));
            gate.upscaled();
        }
        assertFalse(gate.beginFrame(false), "never when it may not");
    }

    @Test
    void stopsAfterAFrameDlssLeftAlone() {
        DlssJitterGate gate = new DlssJitterGate();
        assertTrue(gate.beginFrame(true), "the first frame jitters");
        // DLSS didn't upscale it, as when final can't run: a stretched frame shows the shift once
        for (int frame = 0; frame < 3; frame++) {
            assertFalse(gate.beginFrame(true), "frame " + frame);
        }
        gate.upscaled();
        assertTrue(gate.beginFrame(true), "back once DLSS upscales a frame");
    }
}
