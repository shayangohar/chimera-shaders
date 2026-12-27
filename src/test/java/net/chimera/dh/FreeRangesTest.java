// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FreeRangesTest {
    @Test
    void theTightestHoleIsTaken() {
        FreeRanges free = new FreeRanges(100);
        assertEquals(0, free.take(30));
        assertEquals(30, free.take(10));
        assertEquals(40, free.take(30));
        assertEquals(70, free.take(5));
        free.give(0, 30);
        free.give(40, 30);
        // both holes and the end have room for it; the end is the smallest
        assertEquals(75, free.take(20));
        assertEquals(0, free.take(25));
        assertEquals(40, free.take(30));
        assertEquals(-1, free.take(6));
        assertEquals(25, free.take(5));
    }

    @Test
    void neighboursJoinAgain() {
        FreeRanges free = new FreeRanges(90);
        for (int start = 0; start < 90; start += 30) assertEquals(start, free.take(30));
        assertEquals(-1, free.take(1));
        free.give(0, 30);
        free.give(60, 30);
        assertFalse(free.whole());
        assertEquals(-1, free.take(31));
        free.give(30, 30);
        assertTrue(free.whole());
        assertEquals(0, free.take(90));
    }

    @Test
    void whatIsFreeCannotBeFreed() {
        FreeRanges free = new FreeRanges(50);
        free.take(20);
        assertThrows(IllegalArgumentException.class, () -> free.give(10, 20));
        assertThrows(IllegalArgumentException.class, () -> free.give(30, 5));
    }

    @Test
    void nothingIsHandedOutTwice() {
        int size = 5000;
        FreeRanges free = new FreeRanges(size);
        boolean[] taken = new boolean[size];
        List<int[]> held = new ArrayList<>();
        Random random = new Random(3);
        for (int i = 0; i < 20000; i++) {
            if (random.nextInt(20) < 11) {
                int length = 1 + random.nextInt(200);
                int start = free.take(length);
                if (start < 0) continue;
                for (int at = start; at < start + length; at++) {
                    assertFalse(taken[at]);
                    taken[at] = true;
                }
                held.add(new int[]{start, length});
            } else if (!held.isEmpty()) {
                int[] range = held.remove(random.nextInt(held.size()));
                for (int at = range[0]; at < range[0] + range[1]; at++) taken[at] = false;
                free.give(range[0], range[1]);
            }
        }
        held.forEach(range -> free.give(range[0], range[1]));
        assertTrue(free.whole());
    }
}
