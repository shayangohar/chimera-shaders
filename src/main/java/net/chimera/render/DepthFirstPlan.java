// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.DepthFirst.Turn;

import java.util.List;

/**
 * Which turns each frame's terrain takes. First today's way with the depth pipeline checked against it, then today's
 * way over the depth, with the pipeline for colours checked; both show today's picture. Only a program that has passed
 * both draws depth first. The colours are then checked in part every few frames, and the depth once more in every other
 * view.
 */
final class DepthFirstPlan {
    /** The draws that have to pass either check, and the most a layer may bring at once. */
    static final int PROOF = 2000;
    static final int LAYER_PROOF = 20;
    /** Every so many frames drawn depth first check one of so many parts. */
    static final int CHECK_EVERY = 4;
    static final int PARTS = 16;

    /** Today's way and depth first; neither goes by earlier frames. */
    static final int TODAY = 0;
    static final int FIRST = 1;
    final FastestWay ways = new FastestWay(0, 0);
    private Object view;
    private int depthPassed;
    private int colourPassed;
    private int frame;
    private boolean another;
    private boolean counts;

    /**
     * The turns of the frame about to be drawn; {@code measured} goes the faster way, else always depth first. Another
     * {@code view}, such as another resolution, is checked and timed anew.
     */
    List<Turn> next(boolean measured, Object view) {
        if (!view.equals(this.view)) {
            this.view = view;
            another = true;
            ways.restart();
        }
        counts = false;
        if (depthPassed < PROOF || another) return DepthFirst.TODAY_CHECKED;
        if (colourPassed < PROOF) return DepthFirst.DEPTH_CHECKED;
        if (measured) {
            int way = ways.next(1 << TODAY | 1 << FIRST);
            counts = ways.counts();
            if (way == TODAY) return DepthFirst.TODAY;
        }
        return ++frame % CHECK_EVERY == 0 ? DepthFirst.FIRST_CHECKED : DepthFirst.FIRST;
    }

    /** Whether the frame's time tells how fast its way is. */
    boolean counts() {
        return counts;
    }

    /** The part of the draws a frame drawn depth first checks. */
    int part() {
        return frame / CHECK_EVERY % PARTS;
    }

    /** {@code draws} passed the check of {@code turn}. True when that was the last the proof needed. */
    boolean checked(Turn turn, int draws) {
        boolean proven = proven();
        int passed = Math.min(draws, LAYER_PROOF);
        if (turn == Turn.CHECK_DEPTH) {
            depthPassed = Math.min(PROOF, depthPassed + passed);
            another = false;
        } else {
            colourPassed = Math.min(PROOF, colourPassed + passed);
        }
        return !proven && proven();
    }

    boolean proven() {
        return depthPassed == PROOF && colourPassed == PROOF;
    }
}
