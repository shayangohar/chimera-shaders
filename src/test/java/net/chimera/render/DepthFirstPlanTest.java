// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.config.TerrainDepthFirst;
import net.chimera.render.DepthFirst.Turn;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static net.chimera.config.TerrainDepthFirst.AUTO;
import static net.chimera.config.TerrainDepthFirst.OFF;
import static net.chimera.config.TerrainDepthFirst.ON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DepthFirstPlanTest {
    private static final Object VIEW = "one view";
    private static final int BOTH = DepthFirstPlan.FIRST | DepthFirstPlan.HIDDEN;
    private static final int PROOF_FRAMES = DepthFirstPlan.PROOF / DepthFirstPlan.LAYER_PROOF;
    private DepthFirstPlan plan = new DepthFirstPlan(false);

    private void prove() {
        for (int i = 0; i < PROOF_FRAMES; i++) {
            plan.checked(Turn.CHECK_DEPTH, 5000);
            plan.checked(Turn.CHECK_COLOUR, 5000);
        }
        plan.next(ON, false, VIEW);
        plan.checked(Turn.CHECK_DEPTH, 5000);
    }

    private static boolean first(List<Turn> turns) {
        return turns.contains(Turn.COLOUR);
    }

    @Test
    void showsTodaysPictureUntilBothChecksPassedForAWhile() {
        for (int i = 0; i < PROOF_FRAMES; i++) {
            assertEquals(DepthFirst.TODAY_CHECKED, plan.next(ON, false, VIEW));
            assertFalse(plan.checked(Turn.CHECK_DEPTH, 5000));
        }
        for (int i = 0; i < PROOF_FRAMES; i++) {
            assertEquals(DepthFirst.DEPTH_CHECKED, plan.next(ON, false, VIEW));
            assertEquals(i == PROOF_FRAMES - 1, plan.checked(Turn.CHECK_COLOUR, 5000));
        }
        assertTrue(first(plan.next(ON, false, VIEW)));
        assertFalse(plan.checked(Turn.CHECK_COLOUR, 10), "proven before");
    }

    @Test
    void emptyFramesProveNothing() {
        for (int i = 0; i < 1000; i++) {
            assertEquals(DepthFirst.TODAY_CHECKED, plan.next(AUTO, false, VIEW));
            plan.checked(Turn.CHECK_DEPTH, 0);
        }
    }

    @Test
    void aProgramThatPassedBeforeIsCheckedOnceInEachView() {
        plan.trust();
        assertEquals(DepthFirst.TODAY_CHECKED, plan.next(ON, false, VIEW));
        assertFalse(plan.checked(Turn.CHECK_DEPTH, 100), "nothing new to keep");
        assertTrue(first(plan.next(ON, false, VIEW)));
        assertEquals(DepthFirst.TODAY_CHECKED, plan.next(ON, false, "another"));
        plan.checked(Turn.CHECK_DEPTH, 100);
        int checks = 0;
        for (int i = 0; i < 4 * DepthFirstPlan.CHECK_EVERY; i++) {
            if (plan.next(ON, false, "another") == DepthFirst.FIRST_CHECKED) checks++;
        }
        assertEquals(4, checks, "and in part as always");
    }

    /** As when a world is joined at a resolution the program has not passed at. */
    @Test
    void anEmptyFrameChecksNoView() {
        plan.trust();
        for (int i = 0; i < 100; i++) {
            assertEquals(DepthFirst.TODAY_CHECKED, plan.next(ON, false, VIEW));
            plan.checked(Turn.CHECK_DEPTH, 0);
        }
        plan.checked(Turn.CHECK_DEPTH, 1);
        assertTrue(first(plan.next(ON, false, VIEW)));
    }

    @Test
    void alwaysOnChecksEveryPartInTurn() {
        prove();
        int checked = 0;
        Set<Integer> parts = new HashSet<>();
        for (int i = 0; i < DepthFirstPlan.CHECK_EVERY * DepthFirstPlan.PARTS * 3; i++) {
            List<Turn> turns = plan.next(ON, false, VIEW);
            assertTrue(first(turns));
            assertFalse(plan.counts());
            if (turns != DepthFirst.FIRST_CHECKED) continue;
            checked++;
            parts.add(plan.part());
        }
        assertEquals(DepthFirstPlan.PARTS * 3, checked);
        assertEquals(DepthFirstPlan.PARTS, parts.size());
    }

    @Test
    void autoDrawsMostlyTheWayInUse() {
        prove();
        int first = 0;
        for (int i = 0; i < FastestWay.APART * 4; i++) if (first(plan.next(AUTO, false, VIEW))) first++;
        assertEquals(4, first);
    }

    @Test
    void anotherResolutionIsCheckedAndTimedAnew() {
        prove();
        plan.next(ON, false, VIEW);
        assertEquals(DepthFirst.TODAY_CHECKED, plan.next(ON, false, "another"));
        assertEquals(DepthFirst.TODAY_CHECKED, plan.next(ON, false, "another"), "until its check is back");
        plan.checked(Turn.CHECK_DEPTH, 100);
        assertTrue(first(plan.next(ON, false, "another")));
    }

    /** Draws {@code frames} frames that take what {@code took} says of their way, and returns the last one's. */
    private int draw(TerrainDepthFirst first, int frames, long... took) {
        for (int i = 0; i < frames; i++) {
            List<Turn> turns = plan.next(first, true, VIEW);
            assertEquals((plan.way() & DepthFirstPlan.FIRST) != 0, first(turns));
            assertEquals(plan.way() == BOTH, turns.contains(Turn.REST), "what is held back needs its turn");
            if (plan.counts()) plan.timed(plan.way(), took[plan.way()]);
            plan.ways.frame(8_000_000, 16_000_000, 1000);
        }
        return plan.way();
    }

    @Test
    void theHiddenIsLeftOutWithoutDepthFirst() {
        assertEquals(DepthFirstPlan.HIDDEN, draw(OFF, 1000, 1000, 1, 700, 1));
        assertEquals(DepthFirst.TODAY, plan.next(OFF, true, VIEW), "one turn, which the test splits");
        plan.next(OFF, false, VIEW);
        assertEquals(DepthFirstPlan.TODAY, plan.way(), "it may not any more");
    }

    @Test
    void theFastestOfAllFourWins() {
        prove();
        assertEquals(BOTH, draw(AUTO, 2000, 1000, 800, 900, 600));
        plan = new DepthFirstPlan(false);
        prove();
        assertEquals(DepthFirstPlan.HIDDEN, draw(AUTO, 2000, 1000, 1300, 700, 950));
    }

    @Test
    void alwaysDepthFirstStillChoosesAboutTheHidden() {
        prove();
        assertEquals(BOTH, draw(ON, 1000, 1, 1000, 1, 700));
        plan = new DepthFirstPlan(false);
        prove();
        assertEquals(DepthFirstPlan.FIRST, draw(ON, 1000, 1, 700, 1, 1000));
    }

    @Test
    void anIntegratedGpuBeginsWithBoth() {
        plan = new DepthFirstPlan(true);
        prove();
        plan.next(AUTO, false, VIEW);
        assertEquals(DepthFirstPlan.TODAY, plan.way(), "until something is known to be hidden");
        plan.next(AUTO, true, VIEW);
        assertEquals(BOTH, plan.way());
        assertEquals(DepthFirstPlan.HIDDEN, draw(AUTO, 2000, 1000, 1300, 700, 950), "and leaves it for a faster one");
    }

    @Test
    void anotherViewForgetsWhichWayWasFaster() {
        prove();
        assertEquals(BOTH, draw(AUTO, 2000, 1000, 800, 900, 700));
        plan.next(AUTO, false, "another");
        plan.checked(Turn.CHECK_DEPTH, 100);
        plan.next(AUTO, false, "another");
        assertEquals(DepthFirstPlan.TODAY, plan.way());
    }

    @Test
    void whatIsShownWhileCheckingIsLeftAlone() {
        assertTrue(plan.proving(ON));
        assertFalse(plan.proving(OFF));
        prove();
        plan.next(ON, true, VIEW);
        assertFalse(plan.proving(ON));
        plan.next(ON, true, "another");
        assertTrue(plan.proving(ON));
    }

    /** The colours that come from the test's own list are checked as the others are. */
    @Test
    void bothTogetherAreCheckedInTurnToo() {
        prove();
        draw(ON, 1000, 1, 1000, 1, 700);
        Set<Integer> parts = new HashSet<>();
        for (int i = 0; i < DepthFirstPlan.CHECK_EVERY * DepthFirstPlan.PARTS; i++) {
            if (plan.next(ON, true, VIEW) == DepthFirst.BOTH_CHECKED) parts.add(plan.part());
        }
        assertEquals(DepthFirstPlan.PARTS, parts.size());
    }

    @Test
    void whatWasTimedWithDepthFirstAlwaysOnSaysNothingOfAuto() {
        prove();
        assertEquals(BOTH, draw(ON, 1000, 1, 1000, 1, 700));
        plan.next(AUTO, true, VIEW);
        assertEquals(DepthFirstPlan.TODAY, plan.way(), "not the hidden alone, which has the number both had");
        assertEquals(0, plan.ways.median(DepthFirstPlan.HIDDEN));
    }
}
