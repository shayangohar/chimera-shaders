// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** What is free in a page. The smallest stretch that is large enough goes first, and the lowest of those. */
final class FreeRanges {
    private final int size;
    private final TreeMap<Integer, Integer> lengths = new TreeMap<>();
    /** Every stretch again, its length above its start. */
    private final TreeSet<Long> byLength = new TreeSet<>();

    FreeRanges(int size) {
        this.size = size;
        add(0, size);
    }

    /** Takes {@code length} in one piece and returns where it starts, or -1 without room for it. */
    int take(int length) {
        Long found = byLength.ceiling((long) length << 32);
        if (found == null) return -1;
        int start = (int) (long) found;
        int left = remove(start) - length;
        if (left > 0) add(start + length, left);
        return start;
    }

    /** Gives back a stretch that {@link #take} returned. */
    void give(int start, int length) {
        Map.Entry<Integer, Integer> before = lengths.floorEntry(start);
        Map.Entry<Integer, Integer> after = lengths.ceilingEntry(start);
        if (before != null && before.getKey() + before.getValue() > start
                || after != null && start + length > after.getKey() || start + length > size) {
            throw new IllegalArgumentException("%d at %d is free already".formatted(length, start));
        }
        if (after != null && start + length == after.getKey()) length += remove(after.getKey());
        if (before != null && before.getKey() + before.getValue() == start) {
            start = before.getKey();
            length += remove(start);
        }
        add(start, length);
    }

    /** Whether nothing is taken. */
    boolean whole() {
        Integer length = lengths.get(0);
        return length != null && length == size;
    }

    private void add(int start, int length) {
        lengths.put(start, length);
        byLength.add((long) length << 32 | start);
    }

    private int remove(int start) {
        int length = lengths.remove(start);
        byLength.remove((long) length << 32 | start);
        return length;
    }
}
