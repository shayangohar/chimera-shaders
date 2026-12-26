// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.framegen.FrameInputs;

/**
 * The game's frames as AMD's generator follows them. A frame with inputs is configured, then prepared, in the order
 * AMD asks for, under a number one higher than the last; a present without inputs switches generation off.
 */
final class FsrFrames {
    /** AMD's calls; each throws where AMD refuses. */
    interface Calls {
        /** Generation on for {@code inputs}, frame {@code frame}. */
        void on(FrameInputs inputs, long frame);

        /** Records what the generator keeps of {@code inputs} into {@code command}. */
        void prepare(long command, FrameInputs inputs, long frame);

        /** Generation off, once the frames AMD holds are shown. */
        void off(long frame);
    }

    private final Calls calls;
    private long frame;
    /** Whether this frame's inputs reached AMD. */
    private boolean inputs;
    private boolean generating;
    private int shown;

    FsrFrames(Calls calls) {
        this.calls = calls;
    }

    void start() {
        inputs = false;
    }

    boolean wantsInputs() {
        return !inputs;
    }

    /** The frame's camera and images while {@code command} records it, taken once a frame. */
    void inputs(long command, FrameInputs given) {
        if (inputs) return;
        frame++;
        // set first: a refusal from here on leaves generation to switch off
        generating = true;
        calls.on(given, frame);
        calls.prepare(command, given, frame);
        inputs = true;
    }

    /** Before the present: generation stays on only for a frame with inputs, and where {@code wanted}. */
    void beforePresent(boolean wanted) {
        if (!wanted || !inputs) stop();
    }

    void afterPresent() {
        inputs = false;
        if (generating) shown++;
    }

    /** Generation off, ahead of the swapchain's end or a present without inputs. */
    void stop() {
        if (!generating) return;
        generating = false;
        calls.off(frame);
    }

    boolean generating() {
        return generating;
    }

    /** Presents with a generated frame since {@link #unproven}. */
    int shown() {
        return shown;
    }

    /** Counts {@link #shown} afresh, for a generator that has yet to show one. */
    void unproven() {
        shown = 0;
    }
}
