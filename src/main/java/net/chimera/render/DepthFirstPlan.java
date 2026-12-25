// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.DepthFirst.Turn;

import java.util.List;

/**
 * Which turns each frame's terrain takes. First today's way with the depth pipeline checked against it, then today's
 * way over the depth, with the pipeline for colours checked; both show today's picture. Only a program that has passed
 * both draws depth first. The colours are then checked in part every few frames, and the depth whenever a trial or
 * {@link #REST} brings a frame of today's way.
 */
final class DepthFirstPlan {
    /** The draws that have to pass either check, and the most a layer may bring at once. */
    static final int PROOF = 2000;
    static final int LAYER_PROOF = 20;
    /** Every so many frames drawn depth first check one of so many parts. */
    static final int CHECK_EVERY = 4;
    static final int PARTS = 16;
    /** The frames between two that go today's way to be checked, where no trial draws any. */
    static final int REST = 3600;

    /** Today's way and depth first; neither goes by earlier frames. */
    private final FastestWay ways = new FastestWay(0, 0);
    private Object view;
    private int depthPassed;
    private int colourPassed;
    private int frame;
    private int sinceToday;
    private boolean trialChecked;

    /**
     * The turns of the frame about to be drawn; {@code measured} goes the faster way, else always depth first. Times
     * from before another {@code view} no longer count.
     */
    List<Turn> next(boolean measured, Object view) {
        if (!view.equals(this.view)) ways.restart();
        this.view = view;
        if (depthPassed < PROOF) return DepthFirst.TODAY_CHECKED;
        if (colourPassed < PROOF) return DepthFirst.DEPTH_CHECKED;
        boolean first = measured ? ways.next(0b11) == 1 : sinceToday < REST;
        if (!ways.trying()) trialChecked = false;
        if (first) {
            sinceToday++;
            return ++frame % CHECK_EVERY == 0 ? DepthFirst.FIRST_CHECKED : DepthFirst.FIRST;
        }
        sinceToday = 0;
        // until one of each trial's has passed
        return measured && (trialChecked || !ways.trying()) ? DepthFirst.TODAY : DepthFirst.TODAY_CHECKED;
    }

    /** Whether the frame's time tells how fast its way is. */
    boolean counts() {
        return proven() && ways.counts();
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
            trialChecked = true;
        } else {
            colourPassed = Math.min(PROOF, colourPassed + passed);
        }
        return !proven && proven();
    }

    private boolean proven() {
        return depthPassed == PROOF && colourPassed == PROOF;
    }

    void waited(long gpu, long frame) {
        ways.waited(gpu, frame);
    }

    /** True when it changed which way goes {@link #first}. */
    boolean timed(boolean depthFirst, long ticks) {
        int before = ways.fastest();
        ways.timed(depthFirst ? 1 : 0, ticks);
        return ways.fastest() != before;
    }

    /** Whether measured frames go depth first, but for those of a trial. */
    boolean first() {
        return ways.fastest() == 1;
    }
}
