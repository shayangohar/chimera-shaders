// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FastestWayTest {
    private static final int ALL = 0b1111;
    private final FastestWay ways = new FastestWay(0, 0, 0, 0);
    private final Random random = new Random(3);
    private final int[] drawn = new int[4];
    private int changes;

    private int wait = 50;

    /** Draws {@code frames}, whose times come back at once: {@code took} per way, up to {@code noise} longer. */
    private void draw(int frames, int allowed, double noise, double... took) {
        for (int i = 0; i < frames; i++) {
            int before = ways.fastest();
            int way = ways.next(allowed);
            drawn[way]++;
            ways.waited(wait, 1000);
            ways.timed(way, (long) (took[way] * 1000 * (1 + noise * random.nextDouble())));
            if (ways.fastest() != before) changes++;
        }
    }

    @Test
    void aClearWinnerTakesAFewFramesOfEach() {
        draw(4 * FastestWay.FEWEST, ALL, 0.05, 100, 90, 80, 60);
        assertEquals(3, ways.fastest());
        draw(FastestWay.SHORTEST_STAY, ALL, 0.05, 100, 90, 80, 60);
        assertEquals(FastestWay.SHORTEST_STAY + FastestWay.FEWEST, drawn[3], "it stays");
        draw(4 * FastestWay.MOST, ALL, 0.05, 60, 90, 80, 100);
        assertEquals(0, ways.fastest(), "the view changed");
    }

    @Test
    void aSlowWayIsGivenUpBeforeTheCloseOnesAreTold() {
        draw(4 * FastestWay.MOST, ALL, 0.04, 100, 100.5, 200, 99.5);
        assertEquals(FastestWay.FEWEST, drawn[2]);
    }

    @Test
    void closeWaysDoNotTakeTurns() {
        draw(200_000, ALL, 0.04, 100, 99, 101, 100);
        assertTrue(changes <= 2, changes + " changes");
    }

    @Test
    void trialsThatChangeNothingGrowRare() {
        draw(200_000, ALL, 0.05, 60, 100, 100, 100);
        assertTrue(200_000 - drawn[0] < 200_000 / 100, 200_000 - drawn[0] + " frames drawn a slower way");
    }

    @Test
    void aWayNoLongerAllowedIsLeftAtOnce() {
        draw(100, ALL, 0.05, 100, 90, 80, 60);
        assertEquals(3, ways.fastest());
        assertEquals(0b101 >> ways.next(0b101) & 1, 1);
        draw(100, 0b101, 0.05, 100, 90, 80, 60);
        assertEquals(2, ways.fastest());
        draw(100, 0, 0.05, 100, 90, 80, 60);
        assertEquals(0, ways.fastest());
    }

    @Test
    void aWayThatWarmsUpIsTriedForFramesInARow() {
        FastestWay warming = new FastestWay(0, 8);
        StringBuilder order = new StringBuilder();
        for (int i = 0; i < 2 * (1 + 8 + FastestWay.FEWEST); i++) {
            int way = warming.next(0b11);
            order.append(way == 0 ? 't' : warming.counts() ? 'W' : 'w');
        }
        String round = "twwwwwwww" + "W".repeat(FastestWay.FEWEST);
        assertEquals(round + round, order.toString());
        warming.next(0b11);
        warming.next(0b11);
        warming.cut();
        for (int i = 0; i < 8; i++) {
            warming.next(0b11);
            assertFalse(warming.counts(), "the view was cut");
        }
        warming.next(0b11);
        assertTrue(warming.counts());
    }

    @Test
    void aTrialWhoseTimesNeverComeEnds() {
        for (int i = 0; i < FastestWay.LONGEST_TRIAL; i++) {
            ways.next(ALL);
            // such as a pipeline that isn't ready, so that the frame was drawn in way 0
            ways.timed(0, 100_000);
        }
        assertTrue(ways.trying());
        assertEquals(0, ways.next(ALL));
        assertFalse(ways.trying());
    }

    @Test
    void aFasterGpuGainsNothingWhereFramesDoNotWaitForIt() {
        wait = 10;
        draw(1000, ALL, 0.05, 100, 90, 80, 60);
        assertEquals(0, ways.fastest());
        wait = 50;
        draw(FastestWay.LONGEST_STAY, ALL, 0.05, 100, 90, 80, 60);
        assertEquals(3, ways.fastest());
    }

    @Test
    void anotherViewIsTriedAnew() {
        draw(200, ALL, 0.05, 100, 90, 80, 60);
        assertFalse(ways.trying());
        ways.restart();
        ways.next(ALL);
        assertTrue(ways.trying());
        assertEquals(3, ways.fastest(), "until the times say otherwise");
    }
}
