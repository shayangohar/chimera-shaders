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
        plan.next(false, VIEW);
        plan.checked(Turn.CHECK_DEPTH, 5000);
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
    void alwaysOnChecksEveryPartInTurn() {
        prove();
        int checked = 0;
        Set<Integer> parts = new HashSet<>();
        for (int i = 0; i < DepthFirstPlan.CHECK_EVERY * DepthFirstPlan.PARTS * 3; i++) {
            List<Turn> turns = plan.next(false, VIEW);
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
        for (int i = 0; i < FastestWay.APART * 4; i++) if (first(plan.next(true, VIEW))) first++;
        assertEquals(4, first);
    }

    @Test
    void anotherResolutionIsCheckedAndTimedAnew() {
        prove();
        plan.next(false, VIEW);
        assertEquals(DepthFirst.TODAY_CHECKED, plan.next(false, "another"));
        assertEquals(DepthFirst.TODAY_CHECKED, plan.next(false, "another"), "until its check is back");
        plan.checked(Turn.CHECK_DEPTH, 100);
        assertTrue(first(plan.next(false, "another")));
    }
}
