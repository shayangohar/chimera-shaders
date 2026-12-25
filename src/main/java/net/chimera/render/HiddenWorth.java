// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

/**
 * Whether enough terrain is hidden to pay for finding it. Only a test can tell, so until some have, and wherever
 * they find too little, terrain draws in today's order and one frame in {@link #REST_FRAMES} is tested on the side.
 */
final class HiddenWorth {
    /**
     * The hidden quads that pay for the test. On an RTX 5080 it takes 30 to 50 us and a thousand quads 0.14 to 0.24;
     * on a Radeon iGPU 200 to 500 us and 3 to 17.
     */
    static final int DISCRETE = 250_000;
    static final int INTEGRATED = 60_000;
    static final int REST_FRAMES = 60;
    /** The tests in a row that have to disagree with what is done now before it changes. */
    static final int AGREEING = 3;

    private boolean worth;
    private int differing;
    private int resting;

    /** Whether sections are left out, not just tested. */
    boolean worth() {
        return worth;
    }

    /** Whether the frame about to draw is tested; ask once a frame. */
    boolean tests() {
        if (worth) return true;
        if (resting > 0) {
            resting--;
            return false;
        }
        resting = REST_FRAMES;
        return true;
    }

    /** A test found {@code hidden} quads nothing showed of; less than {@code needed} will do to go on with it. */
    void found(int hidden, int needed) {
        boolean enough = hidden >= (worth ? needed * 2 / 3 : needed);
        differing = enough == worth ? 0 : differing + 1;
        if (differing == AGREEING) {
            worth = enough;
            differing = 0;
            resting = REST_FRAMES;
        } else if (differing > 0) {
            resting = 0;
        }
    }

    /** Starts over with a test at the next frame. */
    void restart() {
        worth = false;
        differing = 0;
        resting = 0;
    }
}
