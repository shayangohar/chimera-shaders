// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FastestWayTest {
    private static final int ALL = 0b1111;
    private static final long MILLI = 1_000_000L;
    /** What a frame draws besides, in ms. */
    private static final int REST = 10;
    /** How many frames late a time comes. */
    private static final int LATE = 3;

    private record Timed(int way, long ticks) {}

    private FastestWay ways = new FastestWay(0, 0, 0, 0);
    private final Random random = new Random(3);
    private final Deque<Timed> underWay = new ArrayDeque<>();
    private final int[] drawn = new int[4];
    private double noise = 0.04;
    /** The share of each frame that waits for the GPU, unless {@link #work} says. */
    private double waiting = 0.5;
    /** What the render thread takes for a frame, in ms, so that only longer ones wait; 0 leaves it to the share. */
    private double work;
    private int sections = 1000;
    private int changes;
    /** The most frames in a row in a way other than the one in use. */
    private int longestRow;
    private int row;

    /** Draws {@code seconds} of frames whose terrain takes {@code took} ms per way, up to {@link #noise} longer. */
    private void draw(double seconds, int allowed, double... took) {
        Arrays.fill(drawn, 0);
        for (double left = seconds * 1000; left > 0;) {
            int before = ways.fastest();
            int way = ways.next(allowed);
            drawn[way]++;
            row = way == before ? 0 : row + 1;
            longestRow = Math.max(longestRow, row);
            double millis = took[way] * (1 + noise * random.nextDouble());
            underWay.add(new Timed(ways.counts() ? way : -1, (long) (millis * MILLI)));
            if (underWay.size() > LATE) {
                Timed timed = underWay.remove();
                if (timed.way >= 0) ways.timed(timed.way, timed.ticks);
            }
            double frame = Math.max(work, millis + REST);
            double waits = work == 0 ? frame * waiting : frame - work;
            left -= frame;
            ways.frame((long) (waits * MILLI), (long) (frame * MILLI), sections);
            if (ways.fastest() != before) changes++;
        }
    }

    private int others() {
        return Arrays.stream(drawn).sum() - drawn[ways.fastest()];
    }

    @Test
    void theFastestIsFoundWithinSeconds() {
        draw(10, ALL, 54, 40, 30, 25);
        assertEquals(3, ways.fastest());
        assertEquals(1, longestRow, "single frames of another way");
    }

    /** The first trial of a card on which a way costs far more, and what comes after it. */
    @Test
    void aFarSlowerWayIsLeftAtAGlanceAndTriedAgainInTime() {
        draw(5, 0b11, 30, 54);
        assertEquals(0, ways.fastest());
        assertEquals(FastestWay.GLANCE, drawn[1], "long frames");
        draw(3600, 0b11, 30, 54);
        assertEquals(11 * FastestWay.GLANCE, drawn[1], "every five minutes");
        assertEquals(1, longestRow);
        sections = 3000;
        draw(120, 0b11, 30, 54);
        // once on the way to the new count of sections, and once near it
        assertEquals(2 * FastestWay.GLANCE, drawn[1], "in another scene");
    }

    @Test
    void theWayLeftBehindIsTriedAsRarely() {
        draw(10, 0b11, 54, 30);
        assertEquals(1, ways.fastest());
        draw(3600, 0b11, 54, 30);
        assertEquals(11 * FastestWay.GLANCE, drawn[0]);
    }

    /** Every trial of one takes a row of slow frames. */
    @Test
    void aSlowerWayThatWarmsUpWaitsForAnotherScene() {
        ways = new FastestWay(0, 0, 14, 14);
        draw(60, ALL, 25, 13, 26, 10);
        assertEquals(3, ways.fastest());
        draw(3600, ALL, 25, 13, 26, 10);
        assertEquals(0, drawn[2]);
        assertTrue(drawn[0] > 0, "the others needn't");
        sections = 3000;
        draw(120, ALL, 25, 13, 26, 10);
        assertTrue(drawn[2] > 0);
    }

    /** Plains and a forest can have as many sections. */
    @Test
    void aSceneThatLooksTheSameIsNoticedInTime() {
        draw(10, 0b11, 54, 30);
        assertEquals(1, ways.fastest());
        draw(400, 0b11, 20, 30);
        assertEquals(0, ways.fastest());
    }

    /** Hidden terrain on plains, then in a forest of as many sections. */
    @Test
    void aSlowerWayThatWarmsUpIsTriedAgainWithMoreToGain() {
        ways = new FastestWay(0, 14);
        ways.gain(30_000);
        draw(60, 0b11, 15, 17);
        assertEquals(0, ways.fastest());
        ways.gain(40_000);
        draw(3600, 0b11, 41, 33);
        assertEquals(0, drawn[1], "little more than when it lost");
        ways.gain(80_000);
        draw(30, 0b11, 41, 33);
        assertEquals(1, ways.fastest());
    }

    @Test
    void withMoreToGainAWayInUseNeedsNoTrial() {
        ways = new FastestWay(0, 0, 14, 14);
        ways.gain(30_000);
        draw(60, ALL, 25, 13, 26, 10);
        ways.gain(80_000);
        draw(3600, ALL, 25, 13, 26, 10);
        assertEquals(0, drawn[2]);
    }

    @Test
    void anotherSceneIsNoticed() {
        draw(60, 0b11, 54, 30);
        assertEquals(1, ways.fastest());
        sections = 200;
        draw(60, 0b11, 20, 30);
        assertEquals(0, ways.fastest());
    }

    /** Turning round changes what is in view for a moment only. */
    @Test
    void aGlanceElsewhereIsNoOtherScene() {
        draw(60, 0b11, 54, 30);
        for (int i = 0; i < 20; i++) {
            sections = i % 2 == 0 ? 400 : 1600;
            draw(2, 0b11, 54, 30);
            assertEquals(0, drawn[0]);
        }
    }

    @Test
    void closeWaysAreTriedEverMoreRarelyAndDoNotTakeTurns() {
        draw(3600, ALL, 30, 29.7, 30.3, 30);
        assertTrue(changes <= 2, changes + " changes");
        draw(3600, ALL, 30, 29.7, 30.3, 30);
        assertTrue(others() < 20 * 4 * FastestWay.MOST, others() + " frames of the others in an hour");
    }

    @Test
    void aSmallGainIsTaken() {
        noise = 0.02;
        draw(30, 0b11, 30, 28);
        assertEquals(1, ways.fastest());
    }

    @Test
    void aFasterGpuGainsNothingWhereFramesDoNotWaitForIt() {
        waiting = 0.01;
        draw(60, ALL, 30, 25, 20, 15);
        assertEquals(0, ways.fastest());
        waiting = 0.5;
        draw(600, ALL, 30, 25, 20, 15);
        assertEquals(3, ways.fastest());
        waiting = 0;
        draw(15, ALL, 30, 25, 20, 15);
        assertEquals(0, ways.fastest(), "the others take the render thread longer");
    }

    @Test
    void aWayIsLeftWhileTheRenderThreadIsTheSlowerOne() {
        work = 20;
        draw(10, ALL, 30, 25, 20, 15);
        assertEquals(3, ways.fastest());
        work = 60;
        draw(10, ALL, 30, 25, 20, 15);
        assertEquals(0, ways.fastest());
        draw(3600, ALL, 30, 25, 20, 15);
        assertEquals(0, others(), "a trial without use");
        work = 20;
        draw(10, ALL, 30, 25, 20, 15);
        assertEquals(3, ways.fastest());
    }

    /** With way 0 frames wait for the GPU, and with way 3 they don't. */
    @Test
    void aWayThatEndsTheWaitingIsGivenUpEverMoreRarely() {
        work = 30;
        draw(3600, ALL, 30, 25, 20, 15);
        assertTrue(changes < 40, changes + " changes in an hour");
        int all = Arrays.stream(drawn).sum();
        assertTrue(drawn[0] < all / 50, drawn[0] + " of " + all + " frames in the slower way");
    }

    @Test
    void aWayGivenUpDoesNotComeBackForLongWhereItIsSlower() {
        draw(6, ALL, 30, 25, 20, 15);
        waiting = 0;
        sections = 2500;
        draw(15, ALL, 30, 25, 20, 15);
        assertEquals(0, ways.fastest());
        waiting = 0.5;
        draw(20, ALL, 10, 25, 20, 15);
        assertEquals(0, ways.fastest());
        int all = Arrays.stream(drawn).sum();
        assertTrue(drawn[0] > all / 2, drawn[0] + " of " + all + " frames in the faster way");
    }

    /** However long ago the last trial was, and however slowly the scene changed. */
    @Test
    void aWayGivenUpLongAgoIsTriedAnewInAnotherScene() {
        draw(6, ALL, 30, 25, 20, 15);
        waiting = 0;
        sections = 2500;
        draw(60, ALL, 30, 25, 20, 15);
        waiting = 0.5;
        draw(20, ALL, 10, 25, 20, 15);
        assertEquals(0, ways.fastest());
        int all = Arrays.stream(drawn).sum();
        assertTrue(drawn[0] > all / 2, drawn[0] + " of " + all + " frames in the faster way");
    }

    @Test
    void aSceneThatDriftsIsAnotherOneInTheEnd() {
        draw(6, ALL, 30, 25, 20, 15);
        for (int now : new int[] {1500, 2000}) {
            waiting = 0;
            sections = now;
            draw(15, ALL, 30, 25, 20, 15);
            waiting = 0.5;
            draw(8, ALL, 10, 25, 20, 15);
        }
        draw(20, ALL, 10, 25, 20, 15);
        assertEquals(0, ways.fastest());
        assertEquals(0, others() * 20 / Arrays.stream(drawn).sum(), "hardly a frame in another way");
    }

    /** One that only stood in while the best wasn't allowed is not what comes back. */
    @Test
    void theBestWayComesBackAfterItsStandIn() {
        draw(20, ALL, 30, 25, 20, 15);
        waiting = 0;
        draw(8, 0b0111, 30, 25, 20, 15);
        assertEquals(0, ways.fastest());
        waiting = 0.5;
        draw(5, ALL, 30, 25, 20, 15);
        int all = Arrays.stream(drawn).sum();
        assertTrue(drawn[3] > all * 3 / 4, drawn[3] + " of " + all + " frames in the best way");
    }

    /** As when walking in and out of a forest. */
    @Test
    void eachSceneDoesNotGiveItUpAnew() {
        work = 30;
        int slower = 0;
        int all = 0;
        for (int scene = 0; scene < 40; scene++) {
            sections = scene % 2 == 0 ? 1000 : 2500;
            draw(90, ALL, 30, 25, 20, 15);
            slower += drawn[0];
            all += Arrays.stream(drawn).sum();
        }
        assertTrue(slower < all / 40, slower + " of " + all + " frames in the slower way");
    }

    @Test
    void waitingNowAndThenBarelyEnoughDoesNotHaveWaysTakeTurns() {
        for (int i = 0; i < 720; i++) {
            waiting = FastestWay.WAITING * (i % 2 == 0 ? 0.8 : 1.2);
            draw(5, ALL, 30, 25, 20, 15);
        }
        assertTrue(changes < 10, changes + " changes in an hour");
    }

    @Test
    void aWayIsNotLeftWhileHeld() {
        draw(10, ALL, 30, 25, 20, 15);
        waiting = 0;
        ways.hold(true);
        draw(60, ALL, 30, 25, 20, 15);
        assertEquals(3, ways.fastest(), "such as a chunk reload, when the render thread is busiest");
    }

    /** As after a chunk reload, when the render thread is busiest. */
    @Test
    void framesThatComeToWaitForTheGpuGetATrialWithinSeconds() {
        waiting = 0.01;
        draw(60, ALL, 30, 25, 20, 15);
        draw(3600, ALL, 30, 25, 20, 15);
        assertEquals(0, others(), "a trial without use");
        waiting = 0.5;
        draw(10, ALL, 30, 25, 20, 15);
        assertEquals(3, ways.fastest());
    }

    @Test
    void aTrialWaitsWhileHeldAndTheWayInUseStays() {
        ways.hold(true);
        draw(60, ALL, 30, 25, 20, 15);
        assertEquals(0, others());
        ways.hold(false);
        draw(10, ALL, 30, 25, 20, 15);
        assertEquals(3, ways.fastest());
        ways.hold(true);
        draw(60, ALL, 3, 5, 5, 5);
        assertEquals(3, ways.fastest(), "times that won't last");
        assertEquals(0, others());
        ways.hold(false);
        draw(10, ALL, 3, 5, 5, 5);
        assertEquals(0, ways.fastest());
    }

    @Test
    void aWayNoLongerAllowedIsLeftAtOnce() {
        draw(10, ALL, 54, 40, 30, 25);
        assertEquals(3, ways.fastest());
        assertTrue((0b101 >> ways.next(0b101) & 1) != 0);
        draw(10, 0b101, 54, 40, 30, 25);
        assertEquals(0, drawn[1] + drawn[3]);
        assertEquals(2, ways.fastest());
        draw(1, 0, 54, 40, 30, 25);
        assertEquals(0, others());
        assertEquals(0, ways.fastest());
    }

    /** An integrated GPU's times for terrain, once the view hides too little to leave any out. */
    @Test
    void theNextBestTakesOverFromAWayNoLongerAllowed() {
        draw(60, ALL, 25, 13, 26, 10);
        assertEquals(3, ways.fastest());
        draw(5, 0b0011, 25, 13, 26, 10);
        assertEquals(1, ways.fastest());
        assertTrue(drawn[0] <= FastestWay.GLANCE, drawn[0] + " frames of the slowest");
    }

    /** Looking to and fro between a forest and open land, where nothing is hidden. */
    @Test
    void aWayAllowedAgainGoesOnWithoutATrial() {
        ways = new FastestWay(0, 0, 14, 14);
        draw(60, ALL, 25, 13, 26, 10);
        longestRow = 0;
        int trials = 0;
        for (int i = 0; i < 30; i++) {
            sections = 300;
            draw(10, 0b0011, 25, 13, 26, 10);
            assertTrue(drawn[0] <= FastestWay.GLANCE, drawn[0] + " frames of the slowest");
            sections = 1000;
            draw(5, ALL, 25, 13, 26, 10);
            assertEquals(3, ways.fastest());
            if (others() > 0) trials++;
        }
        assertEquals(1, trials, "in eight minutes, as without looking away");
        assertEquals(1, longestRow);
    }

    @Test
    void whatWasKnownOfAWayAllowedAgainGrowsOldAllTheSame() {
        ways = new FastestWay(0, 0, 14, 14);
        draw(60, ALL, 25, 13, 26, 10);
        for (int i = 0; i < 15; i++) {
            draw(10, 0b0011, 25, 9, 26, 12);
            draw(15, ALL, 25, 9, 26, 12);
        }
        assertEquals(1, ways.fastest(), "after six minutes");
    }

    @Test
    void anotherLevelGoesByTheOldOrderWhileItsChunksLoad() {
        draw(60, ALL, 25, 13, 26, 10);
        ways.hold(true);
        draw(20, 0b0011, 25, 13, 26, 10);
        assertEquals(0, drawn[0]);
        ways.hold(false);
        draw(10, 0b0011, 13, 25, 26, 10);
        assertEquals(0, ways.fastest(), "and has a trial of its own then");
    }

    @Test
    void anotherResolutionForgetsTheOrder() {
        draw(60, ALL, 25, 13, 26, 10);
        ways.anotherView();
        assertEquals(3, ways.fastest(), "the way in use stays until a trial");
        assertEquals(0, ways.next(0b0011));
    }

    @Test
    void aWayThatWarmsUpIsTriedForFramesInARow() {
        FastestWay warming = new FastestWay(0, 8);
        StringBuilder order = new StringBuilder();
        for (int i = 0; i < 2 * 28; i++) {
            int way = warming.next(0b11);
            order.append(way == 0 ? warming.counts() ? 'T' : 't' : warming.counts() ? 'W' : 'w');
        }
        String round = "t".repeat(8) + "TTTTTT" + "w".repeat(8) + "WWWWWW";
        assertEquals(round + round, order.toString());
        for (int i = 0; i < 20; i++) warming.next(0b11);
        warming.cut();
        assertEquals(0, warming.next(0b11), "the view was cut, so its row starts over");
    }

    @Test
    void aTrialWhoseTimesNeverComeEnds() {
        for (int i = 0; i < FastestWay.LONGEST_TRIAL; i++) {
            ways.next(ALL);
            // such as a pipeline that isn't ready, so that every frame was drawn in way 0
            ways.timed(0, 100_000);
        }
        assertTrue(ways.next(ALL) == 0 && !ways.counts());
        for (int i = 0; i < 2 * FastestWay.APART; i++) {
            ways.next(ALL);
            assertFalse(ways.counts());
        }
    }

    @Test
    void anotherResolutionIsTriedAnew() {
        draw(20, 0b11, 54, 30);
        ways.anotherView();
        draw(5, 0b11, 20, 30);
        assertEquals(0, ways.fastest());
    }

    @Test
    void theWayToBeginWithComesBackOnceAllowedAgain() {
        ways.startWith(3);
        assertEquals(0, ways.next(1), "not allowed yet");
        assertEquals(3, ways.next(1 | 1 << 3));
        assertEquals(3, ways.fastest());
        assertEquals(0, ways.next(1), "no longer allowed");
        ways.hold(true);
        assertEquals(3, ways.next(1 | 1 << 3), "as in another dimension, whose chunks are loading");
        ways.hold(false);
        draw(10, 0b1001, 20, 0, 0, 30);
        assertEquals(0, ways.fastest(), "given up like any other");
        assertEquals(0, ways.next(1));
        draw(1, 0b1001, 20, 0, 0, 30);
        assertEquals(0, ways.fastest(), "and that is for good");
    }
}
