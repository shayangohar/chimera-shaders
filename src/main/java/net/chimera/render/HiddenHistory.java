// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

/** Which sections a view saw lately. It only picks what draws first, so a wrong answer costs time alone. */
final class HiddenHistory {
    /** How long a hidden section still draws first; else jitter would change the draw order at its edge. */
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

    void forget() {
        known = false;
        frame += FRAMES_FIRST;
    }
}
