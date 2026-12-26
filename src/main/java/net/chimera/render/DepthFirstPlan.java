// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.config.TerrainDepthFirst;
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

    /** The ways as bits: depth first, and with what is hidden left out. */
    static final int TODAY = 0;
    static final int FIRST = 1;
    static final int HIDDEN = 2;
    /** A program is measured anew before anything is left out. */
    private static final int HIDDEN_WARM_UP = HiddenTerrain.WARM_UP + PlacedCheck.FRESH_FRAMES;
    final FastestWay ways = new FastestWay(0, 0, HIDDEN_WARM_UP, HIDDEN_WARM_UP);

    private Object view;
    private int depthPassed;
    private int colourPassed;
    private int frame;
    private boolean another;
    private boolean counts;
    private int way;
    /** The bits every way has while depth first is always on. */
    private int forced;

    /** On an {@code integrated} GPU both together have nearly always been the best, so they come first. */
    DepthFirstPlan(boolean integrated) {
        if (integrated) ways.startWith(FIRST | HIDDEN);
    }

    /**
     * The turns of the frame about to be drawn. {@code first} says whether and when it may go depth first, and
     * {@code hidden} whether it may leave out what is hidden. Another {@code view}, such as another resolution, is
     * checked and timed anew.
     */
    List<Turn> next(TerrainDepthFirst first, boolean hidden, Object view) {
        if (!view.equals(this.view)) {
            this.view = view;
            another = true;
            ways.restart();
        }
        counts = false;
        way = TODAY;
        int always = first == TerrainDepthFirst.ON ? FIRST : 0;
        // the ways' numbers change their meaning
        if (always != forced) ways.startOver();
        forced = always;
        if (first != TerrainDepthFirst.OFF) {
            if (depthPassed < PROOF || another) return DepthFirst.TODAY_CHECKED;
            if (colourPassed < PROOF) return DepthFirst.DEPTH_CHECKED;
        }
        way = forced | choose(first, hidden);
        if ((way & FIRST) == 0) return DepthFirst.TODAY;
        boolean check = ++frame % CHECK_EVERY == 0;
        if ((way & HIDDEN) == 0) return check ? DepthFirst.FIRST_CHECKED : DepthFirst.FIRST;
        return check ? DepthFirst.BOTH_CHECKED : DepthFirst.BOTH;
    }

    private int choose(TerrainDepthFirst first, boolean hidden) {
        if (hidden && HiddenTerrain.ALWAYS) return first == TerrainDepthFirst.OFF ? HIDDEN : FIRST | HIDDEN;
        if (first != TerrainDepthFirst.AUTO && !hidden) return TODAY;
        int chosen = ways.next(allowed(first == TerrainDepthFirst.AUTO, hidden));
        counts = ways.counts();
        return chosen;
    }

    private static int allowed(boolean first, boolean hidden) {
        int allowed = 1 << TODAY;
        if (first) allowed |= 1 << FIRST;
        if (hidden) allowed |= 1 << HIDDEN;
        return first && hidden ? allowed | 1 << (FIRST | HIDDEN) : allowed;
    }

    /** The way of the frame {@link #next} was asked for. */
    int way() {
        return way;
    }

    /** A frame drawn in {@code way} took {@code ticks}. */
    void timed(int way, long ticks) {
        // where depth first is always on, the choice is between the ways that are
        ways.timed(way & ~forced, ticks);
    }

    /** Whether what the frame shows is still today's picture beside a check, which nothing may disturb. */
    boolean proving(TerrainDepthFirst first) {
        return first != TerrainDepthFirst.OFF && (!proven() || another);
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
