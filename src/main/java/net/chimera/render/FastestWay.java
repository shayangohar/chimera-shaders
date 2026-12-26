// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.render.chunk.WorldRenderer;
import net.vulkanmod.vulkan.device.DeviceManager;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Which of several ways to draw the same picture is fastest, found by timing them so that nobody feels it. A trial puts
 * single frames of the other ways between those of the way in use, and gives up a way that is far slower at a glance.
 * The next one comes the later the more trials in a row change nothing, and leaves out what was clearly slower until
 * the scene is another. A way is a number; way 0 is always there to go back to, and isn't left while the GPU isn't what
 * frames wait for, since the others may cost the render thread more; no trial begins from it until they do.
 */
final class FastestWay {
    /** The timed frames of a way after which it may be given up or taken, and after which it must be. */
    static final int FEWEST = 6;
    static final int MOST = 20;
    /** The frames after which a way slower than any frame of the one in use by this much is given up. */
    static final int GLANCE = 2;
    static final double FAR = 1.25;
    /** How much faster than the way in use another has to be. */
    static final double MARGIN = 0.03;
    /** One frame in so many is another way's. */
    static final int APART = 8;
    /** The frames a trial may take, as times that never come would keep it going. */
    static final int LONGEST_TRIAL = 2000;
    /** The least share of the time that frames wait for the GPU, before a trial and in it. */
    static final double WAITING = 0.03;
    // in nanoseconds
    static final long WAIT_MEMORY = 2_000_000_000L;
    /** The first stay after a trial in which frames didn't wait, as they may well do next. */
    static final long SHORT_STAY = 3_000_000_000L;
    static final long SHORTEST_STAY = 30_000_000_000L;
    static final long LONGEST_STAY = 300_000_000_000L;
    static final long LOAD_MEMORY = 10_000_000_000L;
    /** How many times more or less there is to draw in another scene. */
    static final double ANOTHER_SCENE = 1.6;

    private final int[] warmUps;
    private final long[][] times;
    private final int[] timed;
    /** The median each way last had in a trial; 0 for none. */
    private final long[] medians;
    private int fastest;
    /** The way to go to once it is allowed: one to begin with, or one that no longer was; 0 for none. */
    private int start;
    /** The ways a trial still times against the fastest, a bit each. */
    private int rivals;
    /** The ways clearly slower than the fastest in this scene. */
    private int slower;
    private boolean trying;
    private int trialFrames;
    private int tried;
    /** The frames since the last of another way, then those of it. */
    private int step;
    private long waited;
    private long lasted;
    private double waitedShare;
    /** The share lately, in a trial or not; taken for all until some frames have been seen. */
    private double waitedLately = 1;
    private boolean held;
    /** How long to stay with the fastest before another trial, and how long it has been. */
    private long stay;
    private long stayed;
    private double load;
    private double loadThen;

    /** A way for each of {@code warmUps}, the frames it needs before its time says anything. */
    FastestWay(int... warmUps) {
        this.warmUps = warmUps;
        times = new long[warmUps.length][MOST];
        timed = new int[warmUps.length];
        medians = new long[warmUps.length];
    }

    /** Uses {@code way} from the first time it is allowed, until a trial finds another faster. */
    void startWith(int way) {
        start = way;
    }

    /** The way of the frame about to be drawn, among those with a bit in {@code allowed}; ask once a frame. */
    int next(int allowed) {
        int ways = allowed | 1;
        if ((ways >> fastest & 1) == 0) {
            start = fastest;
            fastest = 0;
            restart();
        }
        if (start != 0 && (ways >> start & 1) != 0) {
            fastest = start;
            start = 0;
            restart();
        }
        if (!trying) {
            int others = ways & ~(1 << fastest) & ~slower;
            if (others == 0 || held || stayed < stay || fastest == 0 && waitedLately < WAITING) return fastest;
            begin(others);
        }
        rivals &= ways;
        if (rivals == 0 || ++trialFrames > LONGEST_TRIAL) {
            keep(fastest);
            return fastest;
        }
        if (++step > gap() + rows()) {
            step = 1;
            turnTo(tried + 1);
        } else if ((rivals >> tried & 1) == 0) {
            step = Math.min(step, gap());
            turnTo(tried + 1);
        }
        return step > gap() ? tried : fastest;
    }

    private void begin(int others) {
        trying = true;
        rivals = others;
        trialFrames = 0;
        step = 0;
        waited = 0;
        lasted = 0;
        Arrays.fill(timed, 0);
        turnTo(fastest + 1);
    }

    /** Tries the first rival from {@code way} on. */
    private void turnTo(int way) {
        tried = way % timed.length;
        while ((rivals >> tried & 1) == 0) tried = (tried + 1) % timed.length;
    }

    /** The frames the way tried has in a row. */
    private int rows() {
        return warmUps[tried] == 0 ? 1 : warmUps[tried] + FEWEST;
    }

    /** The frames of the way in use before them. */
    private int gap() {
        return Math.max(APART - 1, warmUps[fastest] + rows());
    }

    /**
     * Whether the time of the frame {@link #next} was asked for says anything; the others aren't to be given. Of the
     * way in use it is the last frames before another's.
     */
    boolean counts() {
        if (!trying) return false;
        int counted = rows() - warmUps[tried];
        return step > gap() ? step - gap() > warmUps[tried] : step > gap() - counted;
    }

    /** The times found so far no longer hold, such as after a change of resolution. */
    void restart() {
        trying = false;
        rivals = 0;
        slower = 0;
        stay = 0;
    }

    /** While {@code held}, no trial runs, as what it found wouldn't last, such as during a chunk reload. */
    void hold(boolean held) {
        this.held = held;
        if (held) restart();
    }

    /** The ways are others now, and way 0 the one in use. */
    void startOver() {
        fastest = 0;
        Arrays.fill(medians, 0);
        restart();
    }

    /** What the ways had learnt of the view is gone, such as after a teleport. */
    void cut() {
        step = 0;
    }

    /** The way kept since the last trial. */
    int fastest() {
        return fastest;
    }

    /** What {@code way}'s frames took in the last trial it was in, in the clock's ticks; 0 before one. */
    long median(int way) {
        return medians[way];
    }

    /** The way kept, by its name in {@code names}, and the times of the last trial. */
    String choice(List<String> names) {
        double millis = DeviceManager.deviceProperties.limits().timestampPeriod() / 1e6;
        StringBuilder choice = new StringBuilder(names.get(fastest));
        for (int way = 0; way < medians.length; way++) {
            if (medians[way] == 0) continue;
            choice.append(String.format(Locale.ROOT, "; %.2f ms %s", medians[way] * millis, names.get(way)));
        }
        return choice.append(medians[fastest] == 0 ? ", not timed yet" : String.format(Locale.ROOT,
                "; %.0f%% of the time waiting for the GPU", waitedShare * 100)).toString();
    }

    /** A frame is over that lasted {@code frame} nanoseconds, {@code gpu} of them waiting for the GPU. */
    void frame(long gpu, long frame) {
        WorldRenderer terrain = WorldRenderer.getInstance();
        // before the first level VulkanMod has no sections to count
        if (terrain.getSectionGrid() != null) frame(gpu, frame, terrain.getVisibleSectionsCount());
    }

    /**
     * A frame is over that lasted {@code frame} nanoseconds, {@code gpu} of them waiting for the GPU, and had
     * {@code drawn} to draw, in any measure that doesn't depend on the way.
     */
    void frame(long gpu, long frame, int drawn) {
        waited += gpu;
        lasted += frame;
        stayed += frame;
        if (frame > 0) {
            waitedLately += ((double) gpu / frame - waitedLately) * Math.min(1, (double) frame / WAIT_MEMORY);
        }
        load = load == 0 ? drawn : load + (drawn - load) * Math.min(1, (double) frame / LOAD_MEMORY);
        boolean another = load > loadThen * ANOTHER_SCENE || load < loadThen / ANOTHER_SCENE;
        if (!trying && another && stayed > SHORTEST_STAY) restart();
    }

    /** A frame that {@link #counts} was drawn in {@code way} and took {@code ticks}, maybe some frames ago. */
    void timed(int way, long ticks) {
        if (!trying || way != fastest && (rivals >> way & 1) == 0) return;
        times[way][timed[way]++ % MOST] = ticks;
        if (rivals != 0) judge();
    }

    /** Gives up the ways that are clearly slower, and ends the trial once every other is told apart or timed out. */
    private void judge() {
        long[] used = sorted(fastest);
        if (used.length < GLANCE) return;
        boolean done = true;
        for (int way = 0; way < timed.length; way++) {
            if ((rivals >> way & 1) == 0) continue;
            long[] other = sorted(way);
            boolean enough = Math.min(other.length, used.length) >= FEWEST;
            if (other.length >= GLANCE && other[0] > used[used.length - 1] * FAR
                    || enough && other[0] > used[used.length - 1]) {
                rivals &= ~(1 << way);
                medians[way] = median(other);
                if (clearlySlower(other, used)) slower |= 1 << way;
            } else {
                done &= enough && other[other.length - 1] < used[0] || timed[way] >= MOST;
            }
        }
        if (done) settle(used);
    }

    /** Whether every one of {@code way}'s frames took longer than any other, and by more than a change would need. */
    private static boolean clearlySlower(long[] way, long[] other) {
        return way[0] > other[other.length - 1] && median(way) > median(other) * (1 + 2 * MARGIN);
    }

    private void settle(long[] used) {
        int best = fastest;
        long[] least = used;
        medians[fastest] = median(used);
        for (int way = 0; way < timed.length; way++) {
            if ((rivals >> way & 1) == 0) continue;
            long[] other = sorted(way);
            medians[way] = median(other);
            if (faster(other, least)) {
                best = way;
                least = other;
            }
        }
        waitedShare = lasted == 0 ? 0 : (double) waited / lasted;
        // a way in use may itself be why frames no longer wait
        if (fastest == 0 && waitedShare < WAITING) {
            long again = Math.clamp(stay * 2, SHORT_STAY, SHORTEST_STAY);
            keep(0);
            stay = again;
            return;
        }
        if (clearlySlower(used, least)) slower |= 1 << fastest;
        keep(best);
    }

    /** Ends the trial and stays with {@code way}. */
    private void keep(int way) {
        stay = way != fastest ? SHORTEST_STAY : Math.clamp(stay * 2, SHORTEST_STAY, LONGEST_STAY);
        fastest = way;
        stayed = 0;
        loadThen = load;
        trying = false;
        rivals = 0;
    }

    /** Whether {@code other} is below {@code used} by the margin, and by more than their scatter. */
    private static boolean faster(long[] other, long[] used) {
        return median(other) < median(used) * (1 - MARGIN) && median(other) < used[used.length / 4]
                && other[other.length * 3 / 4] < median(used);
    }

    private static long median(long[] sorted) {
        return sorted[sorted.length / 2];
    }

    /** The last times of {@code way}, in order. */
    private long[] sorted(int way) {
        long[] sorted = Arrays.copyOf(times[way], Math.min(timed[way], MOST));
        Arrays.sort(sorted);
        return sorted;
    }
}
