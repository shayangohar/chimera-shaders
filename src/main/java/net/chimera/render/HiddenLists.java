// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.vertex.TerrainBounds;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * A frame's opaque terrain, set out for {@link HiddenTest}: every section with something to draw, and its draws in
 * three lists that each keep the order the sections came in. Sections seen lately draw first, and hide the rest.
 */
final class HiddenLists {
    /** Drawn before the test. */
    static final int FIRST = 0;
    /** Drawn after it, when it finds their section seen. */
    static final int REST = 1;
    /** The cutout layer's, all drawn after it. */
    static final int CUTOUT = 2;
    /** The first two as one in the order the sections came in, which the test writes. */
    static final int WHOLE = 3;
    private static final int LISTS = 3;
    /** A section as hidden_terrain/test.comp reads it. */
    static final int SECTION_BYTES = 9 * Integer.BYTES;
    private static final int EARLY = 1 << 31;

    private final TerrainBatches[] lists = new TerrainBatches[LISTS];
    /** Per list, where each area's draws start. */
    private final int[][] starts = new int[LISTS][64];
    private int areas;
    private int sections;
    /** Per section, who is told what the test finds. */
    private Object[] owners = new Object[0];
    private long records;

    HiddenLists() {
        Arrays.setAll(lists, list -> TerrainBatches.ofSections(512));
    }

    /** Starts over, with section records written from {@code records} on, where {@code room} of them fit. */
    void begin(long records, int room) {
        release();
        for (TerrainBatches list : lists) list.clear();
        areas = 0;
        this.records = records;
        if (owners.length < room) owners = new Object[room + room / 2];
    }

    /** Lets go of the sections. */
    void release() {
        Arrays.fill(owners, 0, sections, null);
        sections = 0;
    }

    /** Starts the next area; the sections added until another starts are its. */
    void area() {
        for (int list = 0; list < LISTS; list++) {
            if (areas == starts[list].length) starts[list] = Arrays.copyOf(starts[list], 2 * areas);
            starts[list][areas] = lists[list].count();
        }
        areas++;
    }

    /**
     * Adds a section by its corner in the level, its opaque draws, and its {@code cutout} ones unless null.
     * {@code early}: it draws before the test.
     */
    void section(Object owner, boolean early, TerrainBatches.Parameters opaque, TerrainBatches.Parameters cutout,
                 int mask, int x, int y, int z) {
        int into = early ? FIRST : REST;
        TerrainBatches draws = roomIn(into);
        TerrainBatches cuts = roomIn(CUTOUT);
        int first = draws.count();
        int order = count(WHOLE);
        int firstCut = cuts.count();
        opaque.chimera$draw(draws, mask);
        if (cutout != null) cutout.chimera$draw(cuts, mask);
        int counts = draws.count() - first | cuts.count() - firstCut << 16;
        if (counts == 0) return;
        long bounds = bounds(opaque, cutout);
        long at = records + (long) sections * SECTION_BYTES;
        owners[sections++] = owner;
        MemoryUtil.memPutInt(at, x);
        MemoryUtil.memPutInt(at + 4, y);
        MemoryUtil.memPutInt(at + 8, z);
        MemoryUtil.memPutInt(at + 12, (int) bounds);
        MemoryUtil.memPutInt(at + 16, (int) (bounds >>> 32));
        MemoryUtil.memPutInt(at + 20, first);
        MemoryUtil.memPutInt(at + 24, firstCut);
        MemoryUtil.memPutInt(at + 28, early ? counts | EARLY : counts);
        MemoryUtil.memPutInt(at + 32, order);
    }

    private TerrainBatches roomIn(int list) {
        if (lists[list].full()) lists[list] = lists[list].grown();
        return lists[list];
    }

    private static long bounds(TerrainBatches.Parameters opaque, TerrainBatches.Parameters cutout) {
        long bounds = TerrainBounds.known(opaque.chimera$bounds());
        if (cutout == null || cutout.chimera$empty()) return bounds;
        long cut = TerrainBounds.known(cutout.chimera$bounds());
        return opaque.chimera$empty() ? cut : TerrainBounds.union(bounds, cut);
    }

    int areas() {
        return areas;
    }

    int sections() {
        return sections;
    }

    Object owner(int section) {
        return owners[section];
    }

    /** The draws of {@code list}, from the buffer's start to its position; the CPU has none for {@link #WHOLE}. */
    ByteBuffer draws(int list) {
        return lists[list].commands();
    }

    int count(int list) {
        return list == WHOLE ? lists[FIRST].count() + lists[REST].count() : lists[list].count();
    }

    int start(int list, int area) {
        return list == WHOLE ? starts[FIRST][area] + starts[REST][area] : starts[list][area];
    }

    /** How many draws the area has in {@code list}. */
    int count(int list, int area) {
        return (area + 1 < areas ? start(list, area + 1) : count(list)) - start(list, area);
    }

    /** The area that draw {@code command} of {@code list} is in; not for {@link #WHOLE}. */
    int areaOf(int list, int command) {
        int area = Arrays.binarySearch(starts[list], 0, areas, command);
        if (area < 0) area = -area - 2;
        // an area without draws in the list starts where the next does
        while (area + 1 < areas && starts[list][area + 1] <= command) area++;
        return area;
    }
}
