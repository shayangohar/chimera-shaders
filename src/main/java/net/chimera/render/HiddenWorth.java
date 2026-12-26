// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

/**
 * Whether enough terrain is hidden to be worth timing ({@link FastestWay}). Only a test can tell, so where too little
 * is known or found, one frame in {@link #REST_FRAMES} is tested with everything drawn.
 */
final class HiddenWorth {
    /**
     * The fewest hidden quads that have paid for the test: on an RTX 5080 it takes 30 to 50 us and a thousand quads
     * 0.14 to 0.24, on a Radeon iGPU 200 to 500 us and 3 to 17.
     */
    static final int DISCRETE = 110_000;
    static final int INTEGRATED = 20_000;
    static final int REST_FRAMES = 60;
    /** The tests in a row that have to disagree with what is done now before it changes. */
    static final int AGREEING = 3;

    private boolean worth;
    private int differing;
    private int resting;

    boolean worth() {
        return worth;
    }

    /** Whether a frame that leaves nothing out is tested all the same; ask once for each. */
    boolean looks() {
        if (worth) return false;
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

    void restart() {
        worth = false;
        differing = 0;
        resting = 0;
    }
}
