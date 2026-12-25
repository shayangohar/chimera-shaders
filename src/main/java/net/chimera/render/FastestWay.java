// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import java.util.Arrays;

/**
 * Which of several ways to draw the same picture is fastest, found by timing them: a trial goes round the ways for a
 * few frames, then the fastest stays for a while, the longer the more trials in a row change nothing. A way that needs
 * some frames to work as it will is tried for several in a row. A way is a number; way 0 is always there to go back to,
 * and is kept while the GPU isn't what frames wait for, since the others may cost the render thread more.
 */
final class FastestWay {
    /** The timed frames of each way after which one may be given up, and after which a trial ends. */
    static final int FEWEST = 6;
    static final int MOST = 20;
    /** The frames a trial may take, as times that never come would keep it going. */
    static final int LONGEST_TRIAL = 1000;
    /** How much faster than the way in use another has to be. */
    static final double MARGIN = 0.03;
    /** The least share of a trial that frames wait for the GPU. */
    static final double WAITING = 0.03;
    static final int SHORTEST_STAY = 600;
    static final int LONGEST_STAY = 9600;

    private final int[] warmUps;
    private final long[][] times;
    private final int[] timed;
    private int fastest;
    /** The ways a trial still goes round, a bit each; 0 between trials. */
    private int rivals;
    private int tried;
    /** The frames {@link #tried} has had in a row. */
    private int row;
    private int stay = SHORTEST_STAY;
    private int staying;
    private int trialFrames;
    private long waited;
    private long lasted;

    /** A way for each of {@code warmUps}, the frames it needs before its time says anything. */
    FastestWay(int... warmUps) {
        this.warmUps = warmUps;
        times = new long[warmUps.length][MOST];
        timed = new int[warmUps.length];
    }

    /** The way of the frame about to be drawn, among those with a bit in {@code allowed}; ask once a frame. */
    int next(int allowed) {
        int ways = allowed | 1;
        if ((ways >> fastest & 1) == 0) {
            fastest = 0;
            restart();
        }
        if (Integer.bitCount(ways) == 1) return fastest;
        if (staying > 0) {
            staying--;
            return fastest;
        }
        if (rivals == 0) {
            rivals = ways;
            trialFrames = 0;
            waited = 0;
            lasted = 0;
            Arrays.fill(timed, 0);
        }
        if (++trialFrames > LONGEST_TRIAL) {
            stay(fastest);
            return fastest;
        }
        rivals &= ways;
        row++;
        int rows = warmUps[tried] == 0 ? 1 : warmUps[tried] + FEWEST;
        while ((rivals >> tried & 1) == 0 || row > rows) {
            tried = (tried + 1) % timed.length;
            row = 1;
            rows = Integer.MAX_VALUE;
        }
        return tried;
    }

    /** Whether the time of the frame {@link #next} was asked for says anything; the others aren't to be given. */
    boolean counts() {
        return rivals != 0 && row > warmUps[tried];
    }

    /** The times found so far no longer hold, such as after a change of resolution. */
    void restart() {
        rivals = 0;
        staying = 0;
        stay = SHORTEST_STAY;
    }

    /** What the ways had learnt of the view is gone, such as after a teleport. */
    void cut() {
        row = 0;
    }

    /** The way kept since the last trial. */
    int fastest() {
        return fastest;
    }

    boolean trying() {
        return rivals != 0;
    }

    /**
     * A frame lasted {@code frame} and waited {@code gpu} of that for the GPU. A trial's frames count together: which
     * of them waits depends on those before it.
     */
    void waited(long gpu, long frame) {
        waited += gpu;
        lasted += frame;
    }

    /** A frame that {@link #counts} was drawn in {@code way} and took {@code ticks}, maybe some frames ago. */
    void timed(int way, long ticks) {
        if ((rivals >> way & 1) == 0 || timed[way] == MOST) return;
        times[way][timed[way]++] = ticks;
        int least = MOST;
        for (int i = 0; i < timed.length; i++) {
            if ((rivals >> i & 1) != 0) least = Math.min(least, timed[i]);
        }
        if (least < FEWEST) return;
        dropSlower();
        if (least == MOST || Integer.bitCount(rivals) == 1) settle();
    }

    /** Gives up each way that was slower in every frame than another in any. */
    private void dropSlower() {
        long[][] sorted = sorted();
        int kept = rivals;
        for (int way = 0; way < sorted.length; way++) {
            for (int other = 0; other < sorted.length; other++) {
                if (sorted[way] != null && sorted[other] != null
                        && sorted[way][0] > sorted[other][sorted[other].length - 1]) kept &= ~(1 << way);
            }
        }
        rivals = kept;
    }

    private void settle() {
        long[][] sorted = sorted();
        int best = (rivals >> fastest & 1) != 0 ? fastest : Integer.numberOfTrailingZeros(rivals);
        for (int way = 0; way < sorted.length; way++) {
            if (sorted[way] != null && way != best && faster(sorted[way], sorted[best])) best = way;
        }
        stay(waited < lasted * WAITING ? 0 : best);
    }

    /** Ends the trial and keeps {@code way}. */
    private void stay(int way) {
        stay = way != fastest ? SHORTEST_STAY : Math.min(LONGEST_STAY, stay * 2);
        fastest = way;
        staying = stay;
        rivals = 0;
    }

    /** Whether {@code other} is below {@code used} by the margin, and by more than their scatter. */
    private static boolean faster(long[] other, long[] used) {
        long median = other[other.length / 2];
        return median < used[used.length / 2] * (1 - MARGIN) && median < used[used.length / 4]
                && other[other.length * 3 / 4] < used[used.length / 2];
    }

    /** Each rival's times in order; null for the rest. */
    private long[][] sorted() {
        long[][] sorted = new long[times.length][];
        for (int way = 0; way < sorted.length; way++) {
            if ((rivals >> way & 1) == 0) continue;
            sorted[way] = Arrays.copyOf(times[way], timed[way]);
            Arrays.sort(sorted[way]);
        }
        return sorted;
    }
}
