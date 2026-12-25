// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.DepthFirst.Turn;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DepthFirstPlanTest {
    private static final Object VIEW = "one view";
    private static final int PROOF_FRAMES = DepthFirstPlan.PROOF / DepthFirstPlan.LAYER_PROOF;
    private final DepthFirstPlan plan = new DepthFirstPlan();

    private void prove() {
        for (int i = 0; i < PROOF_FRAMES; i++) {
            plan.checked(Turn.CHECK_DEPTH, 5000);
            plan.checked(Turn.CHECK_COLOUR, 5000);
        }
    }

    private static boolean first(List<Turn> turns) {
        return turns.contains(Turn.COLOUR);
    }

    @Test
    void showsTodaysPictureUntilBothChecksPassedForAWhile() {
        for (int i = 0; i < PROOF_FRAMES; i++) {
            assertEquals(DepthFirst.TODAY_CHECKED, plan.next(false, VIEW));
            assertFalse(plan.checked(Turn.CHECK_DEPTH, 5000));
        }
        for (int i = 0; i < PROOF_FRAMES; i++) {
            assertEquals(DepthFirst.DEPTH_CHECKED, plan.next(false, VIEW));
            assertEquals(i == PROOF_FRAMES - 1, plan.checked(Turn.CHECK_COLOUR, 5000));
        }
        assertTrue(first(plan.next(false, VIEW)));
        assertFalse(plan.checked(Turn.CHECK_COLOUR, 10), "proven before");
    }

    @Test
    void emptyFramesProveNothing() {
        for (int i = 0; i < 1000; i++) {
            assertEquals(DepthFirst.TODAY_CHECKED, plan.next(true, VIEW));
            plan.checked(Turn.CHECK_DEPTH, 0);
        }
    }

    @Test
    void alwaysOnGoesTodaysWayOnlyToBeChecked() {
        prove();
        int today = 0;
        int checked = 0;
        Set<Integer> parts = new HashSet<>();
        for (int i = 0; i < DepthFirstPlan.REST * 3 + 3; i++) {
            List<Turn> turns = plan.next(false, VIEW);
            if (first(turns)) {
                if (turns == DepthFirst.FIRST_CHECKED) {
                    checked++;
                    parts.add(plan.part());
                }
            } else {
                assertEquals(DepthFirst.TODAY_CHECKED, turns);
                today++;
            }
        }
        assertEquals(3, today);
        assertEquals(DepthFirstPlan.REST * 3 / DepthFirstPlan.CHECK_EVERY, checked);
        assertEquals(DepthFirstPlan.PARTS, parts.size(), "every part is checked in turn");
    }

    @Test
    void autoKeepsTheFasterWayAndChecksTodaysOnceInEveryTrial() {
        prove();
        int trials = 0;
        int checks = 0;
        int first = 0;
        int frames = 40_000;
        boolean trying = false;
        for (int i = 0; i < frames; i++) {
            List<Turn> turns = plan.next(true, VIEW);
            if (plan.counts() && !trying) trials++;
            trying = plan.counts();
            if (first(turns)) first++;
            if (turns == DepthFirst.TODAY_CHECKED) {
                checks++;
                plan.checked(Turn.CHECK_DEPTH, 500);
            }
            plan.waited(1, 10);
            plan.timed(first(turns), first(turns) ? 60 + i % 5 : 100 + i % 7);
        }
        assertTrue(plan.first());
        assertTrue(first > frames * 0.99, first + " frames went depth first");
        assertTrue(trials >= 5, trials + " trials");
        assertEquals(trials - 1, checks, "the first comes right after the proof");
    }

    @Test
    void anotherResolutionIsTimedAnew() {
        prove();
        for (int i = 0; i < 100; i++) {
            List<Turn> turns = plan.next(true, VIEW);
            plan.waited(1, 10);
            plan.timed(first(turns), first(turns) ? 60 : 100);
        }
        assertFalse(plan.counts());
        plan.next(true, "another");
        assertTrue(plan.counts());
    }
}
