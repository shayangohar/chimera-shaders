// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

/**
 * Which sections a view saw lately, by the number each notes when {@link HiddenTest} finds it seen. It only picks
 * what draws first; a wrong answer costs time, and most after a cut, as what is hidden now would all draw first.
 */
final class HiddenHistory {
    /**
     * How long a section still draws first once hidden. One on the edge would else change lists with each frame's
     * jitter, and the draw order with it, which shows where two sections share a depth.
     */
    private static final int FRAMES_FIRST = 16;
    /** A section that was never seen notes 0. */
    private int frame = FRAMES_FIRST;
    private boolean known;

    /** Whether a frame's findings have come in since all was forgotten. */
    boolean known() {
        return known;
    }

    /** Another frame's findings are in; what it saw notes the result. */
    int next() {
        known = true;
        return ++frame;
    }

    boolean lately(int seen) {
        return frame - seen < FRAMES_FIRST;
    }

    /** Leaves no section seen lately. */
    void forget() {
        known = false;
        frame += FRAMES_FIRST;
    }
}
