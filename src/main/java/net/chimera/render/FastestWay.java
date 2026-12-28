// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.render.chunk.WorldRenderer;
import net.vulkanmod.vulkan.device.DeviceManager;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Which of several ways to draw one picture is fastest. A trial times single frames of the other ways between those of
 * the way in use. Trials that change nothing come ever later. What was clearly slower is left out until the scene
 * changes, or for a while where it needs no warm-up. The others may cost the render thread more than way 0, so they
 * are only used while frames wait for the GPU.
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
    /** How long frames may go without waiting before way 0 is used again, the first time. */
    static final long PATIENCE = 1_000_000_000L;
    /** How many times longer the next time, as the way given up may be why they didn't wait. */
    static final int MORE_PATIENCE = 4;
    /** How many times more or less there is to draw in another scene. */
    static final double ANOTHER_SCENE = 1.6;
    /** How many times more a way that warms up has to gain than when it lost, for a scene to be another to it. */
    static final double MORE_TO_GAIN = 1.5;

    private final int[] warmUps;
    /** The ways that have one, a bit each. */
    private final int warming;
    private final long[][] times;
    private final int[] timed;
    /** The median each way last had in a trial; 0 for none. */
    private final long[] medians;
    private int fastest;
    /** The way to go to once it is allowed: one to begin with, or one that no longer was; 0 for none. */
    private int start;
    /** How things stood with it when it was left; null when it needs a trial before anything else. */
    private Standing left;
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
    /** How long it has been too little for any way but 0, and how long that may last. */
    private long idle;
    private long patience = PATIENCE;
    /** The way last left for way 0 as frames didn't wait; 0 for none, or once it is in use again. */
    private int givenUp;
    private boolean held;
    /** How long to stay with the fastest before another trial, and when its last ended. */
    private long stay;
    private long settled;
    /** The time of all frames so far. */
    private long clock;
    private double load;
    /** What there was to draw at the last trial; 0 where none has seen this scene. */
    private double loadThen;
    /** What the ways that warm up have to gain, and what it was when one of them last lost. */
    private int gain;
    private int gainThen;

    /** What the fields of these names hold for the way in use. */
    private record Standing(long stay, long settled, double load, double loadThen, int slower) {}

    /** A way for each of {@code warmUps}, the frames it needs before its time says anything. */
    FastestWay(int... warmUps) {
        this.warmUps = warmUps;
        times = new long[warmUps.length][MOST];
        timed = new int[warmUps.length];
        medians = new long[warmUps.length];
        int warming = 0;
        for (int way = 0; way < warmUps.length; way++) if (warmUps[way] > 0) warming |= 1 << way;
        this.warming = warming;
    }

    /** Uses {@code way} from the first time it is allowed, until a trial finds another faster. */
    void startWith(int way) {
        start = way;
    }

    /** The way of the frame about to be drawn, among those with a bit in {@code allowed}; ask once a frame. */
    int next(int allowed) {
        int ways = allowed | 1;
        if ((ways >> fastest & 1) == 0) leave(ways);
        if (start != 0 && (ways >> start & 1) != 0) goBack();
        resume(ways);
        if (!trying) {
            int others = ways & ~(1 << fastest) & ~ruledOut();
            if (others == 0 || held || clock - settled < stay || fastest == 0 && waitedLately < WAITING) return fastest;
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

    /**
     * The ways too slow for a trial now. In time each gets another, as a scene can look like the last, but one that
     * warms up doesn't: it would take a row of slow frames to lose again.
     */
    private int ruledOut() {
        if (clock - settled >= LONGEST_STAY) slower &= warming;
        return slower;
    }

    /** Uses the next best of {@code ways} until the way in use is among them again. */
    private void leave(int ways) {
        left = new Standing(stay, settled, load, loadThen, slower);
        start = fastest;
        fastest = nextBest(ways);
        restart();
    }

    /** Goes on with the way that was left as if it had been in use all along, so its next trial is no later. */
    private void goBack() {
        fastest = start;
        start = 0;
        restart();
        if (left == null) return;
        stay = left.stay;
        settled = left.settled;
        load = left.load;
        loadThen = left.loadThen;
        slower = left.slower;
        left = null;
    }

    /** Uses way 0, which the render thread is fastest with, until a trial while frames wait for the GPU. */
    private void giveUp() {
        // one that only stands in for the best isn't worth going back to
        givenUp = start != 0 ? start : fastest;
        fastest = 0;
        start = 0;
        left = null;
        trying = false;
        rivals = 0;
        stay = 0;
        idle = 0;
        patience = Math.min(patience * MORE_PATIENCE, LONGEST_STAY);
    }

    /** Which of {@code ways} took least when last timed; 0 when none was. */
    private int nextBest(int ways) {
        int best = 0;
        for (int way = 1; way < medians.length; way++) {
            if ((ways >> way & 1) == 0 || medians[way] == 0) continue;
            if (medians[best] == 0 || medians[way] < medians[best]) best = way;
        }
        return best;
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

    /** Whether the frame {@link #next} was asked for is timed: of the way in use, the last ones before another's. */
    boolean counts() {
        if (!trying) return false;
        int counted = rows() - warmUps[tried];
        return step > gap() ? step - gap() > warmUps[tried] : step > gap() - counted;
    }

    /** Goes back to the way given up once frames wait without it: it needs no trial to be the faster one. */
    private void resume(int ways) {
        if (givenUp == 0 || fastest != 0 || trying || waitedLately < WAITING || (ways >> givenUp & 1) == 0) return;
        fastest = givenUp;
        givenUp = 0;
        stay = SHORTEST_STAY;
        if (anotherScene()) {
            // where it may be the slower one
            slower = 0;
            stay = 0;
        }
        settled = clock;
    }

    /** Another trial is due, but which way was faster is still a fair guess, such as in another level. */
    void restart() {
        trying = false;
        rivals = 0;
        slower = 0;
        stay = 0;
        patience = PATIENCE;
    }

    /** What was timed says nothing of what comes, such as at another resolution. The way in use stays for now. */
    void anotherView() {
        Arrays.fill(medians, 0);
        left = null;
        givenUp = 0;
        restart();
    }

    /** While {@code held}, no trial runs, as what it found wouldn't last, such as during a chunk reload. */
    void hold(boolean held) {
        this.held = held;
        if (!held) return;
        left = null;
        restart();
    }

    /** The ways that warm up have so much to gain now, in any measure. One in use already needs no other trial. */
    void gain(int gain) {
        this.gain = gain;
        boolean lost = (slower & warming) != 0 && (warming >> fastest & 1) == 0;
        if (lost && !trying && gain > gainThen * MORE_TO_GAIN) restart();
    }

    /** The ways are others now, and way 0 the one in use. */
    void startOver() {
        fastest = 0;
        anotherView();
    }

    /** What the ways had learnt of the view is gone, such as after a teleport. */
    void cut() {
        step = 0;
    }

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

    void frame(long gpu, long frame) {
        WorldRenderer terrain = WorldRenderer.getInstance();
        // before the first level VulkanMod has no sections to count
        if (terrain.getSectionGrid() != null) frame(gpu, frame, terrain.getVisibleSectionsCount());
    }

    /**
     * A frame is over that lasted {@code frame} nanoseconds, {@code gpu} of them waiting for the GPU, the display or
     * the player's Max Framerate, and had {@code drawn} to draw, in any measure that doesn't depend on the way.
     */
    void frame(long gpu, long frame, int drawn) {
        waited += gpu;
        lasted += frame;
        clock += frame;
        if (frame > 0) {
            waitedLately += ((double) gpu / frame - waitedLately) * Math.min(1, (double) frame / WAIT_MEMORY);
        }
        idle = fastest == 0 || held || waitedLately >= WAITING ? 0 : idle + frame;
        if (idle > patience) giveUp();
        load = load == 0 ? drawn : load + (drawn - load) * Math.min(1, (double) frame / LOAD_MEMORY);
        if (!trying && loadThen != 0 && anotherScene() && clock - settled > SHORTEST_STAY) {
            // a way that ended the waiting in one scene may well do so in the next
            long learnt = patience / MORE_PATIENCE;
            restart();
            patience = Math.max(patience, learnt);
            loadThen = 0;
        }
    }

    private boolean anotherScene() {
        return load > loadThen * ANOTHER_SCENE || load < loadThen / ANOTHER_SCENE;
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
                if (clearlySlower(other, used)) ruleOut(way);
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
        if (clearlySlower(used, least)) ruleOut(fastest);
        keep(best);
    }

    private void ruleOut(int way) {
        slower |= 1 << way;
        if ((warming >> way & 1) != 0) gainThen = gain;
    }

    private void keep(int way) {
        stay = way != fastest ? SHORTEST_STAY : Math.clamp(stay * 2, SHORTEST_STAY, LONGEST_STAY);
        fastest = way;
        givenUp = 0;
        settled = clock;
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

    private long[] sorted(int way) {
        long[] sorted = Arrays.copyOf(times[way], Math.min(timed[way], MOST));
        Arrays.sort(sorted);
        return sorted;
    }
}
