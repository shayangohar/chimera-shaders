// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.framegen.FrameInputs;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The order and the numbers AMD's generator hears of the game's frames in. */
final class FsrFramesTest {
    private static final FrameInputs INPUTS = null;

    /** AMD's calls in the order they came. */
    private static final class Recorded implements FsrFrames.Calls {
        final List<String> calls = new ArrayList<>();
        boolean refuses;

        @Override
        public void on(FrameInputs inputs, long frame) {
            calls.add("on " + frame);
            if (refuses) throw new FsrApi.Refusal("no");
        }

        @Override
        public void prepare(long command, FrameInputs inputs, long frame) {
            calls.add("prepare " + frame);
        }

        @Override
        public void off(long frame) {
            calls.add("off " + frame);
        }
    }

    private final Recorded amd = new Recorded();
    private final FsrFrames frames = new FsrFrames(amd);

    private void frame(boolean world, boolean wanted) {
        frames.start();
        if (world) frames.inputs(1, INPUTS);
        frames.beforePresent(wanted);
        frames.afterPresent();
    }

    /** AMD asks for the configuration, then the preparation, under a number that goes up by one. */
    @Test
    void eachWorldFrameIsConfiguredThenPrepared() {
        frame(true, true);
        frame(true, true);
        assertEquals(List.of("on 1", "prepare 1", "on 2", "prepare 2"), amd.calls);
        assertTrue(frames.generating());
        assertEquals(2, frames.shown());
    }

    /** A menu switches generation off once, and the next world frame takes the next number. */
    @Test
    void aPresentWithoutInputsSwitchesOffOnce() {
        frame(true, true);
        frame(false, true);
        frame(false, true);
        assertFalse(frames.generating());
        frame(true, true);
        assertEquals(List.of("on 1", "prepare 1", "off 1", "on 2", "prepare 2"), amd.calls);
    }

    /** What rules a frame out after its inputs went, such as a failure, still switches off before the present. */
    @Test
    void anUnwantedFrameSwitchesOff() {
        frame(true, false);
        assertEquals(List.of("on 1", "prepare 1", "off 1"), amd.calls);
        assertEquals(0, frames.shown());
    }

    @Test
    void theInputsAreTakenOnceAFrame() {
        frames.start();
        frames.inputs(1, INPUTS);
        assertFalse(frames.wantsInputs());
        frames.inputs(1, INPUTS);
        assertEquals(List.of("on 1", "prepare 1"), amd.calls);
        frames.start();
        assertTrue(frames.wantsInputs());
    }

    /** The swapchain's end switches off a frame still on its way, and AMD's refusal leaves generation to end. */
    @Test
    void theEndSwitchesOffWhateverStands() {
        frames.stop();
        assertEquals(List.of(), amd.calls, "nothing to switch off");
        amd.refuses = true;
        assertThrows(FsrApi.Refusal.class, () -> frames.inputs(1, INPUTS));
        frames.stop();
        frames.stop();
        assertEquals(List.of("on 1", "off 1"), amd.calls);
    }
}
