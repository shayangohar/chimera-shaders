// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.vertex.TerrainBounds;
import org.lwjgl.BufferUtils;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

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
    private static final int LISTS = 3;
    /** The box from the camera, low and high, then where the waiting draws start in their lists, and how many. */
    static final int SECTION_BYTES = 10 * Integer.BYTES;

    private final TerrainBatches[] lists = new TerrainBatches[LISTS];
    /** Per list, where each area's draws start. */
    private final int[][] starts = new int[LISTS][64];
    private final List<Object> owners = new ArrayList<>();
    private int areas;
    private ByteBuffer sections = BufferUtils.createByteBuffer(1024 * SECTION_BYTES);
    private boolean[] first = new boolean[1024];
    private int[] quads = new int[1024];

    HiddenLists() {
        Arrays.setAll(lists, list -> TerrainBatches.ofSections(512));
    }

    void clear() {
        for (TerrainBatches list : lists) list.clear();
        areas = 0;
        owners.clear();
        sections.clear();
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
     * Adds a section by its opaque draws, and its {@code cutout} ones unless null, with its corner from the camera.
     * {@code owner} is told what the test finds. {@code early}: it draws before the test.
     */
    void section(Object owner, boolean early, TerrainBatches.Parameters opaque, TerrainBatches.Parameters cutout,
                 int mask, float x, float y, float z) {
        for (int list = 0; list < LISTS; list++) {
            if (lists[list].full()) lists[list] = lists[list].grown();
        }
        int before = lists[FIRST].count();
        int rest = lists[REST].count();
        int cut = lists[CUTOUT].count();
        opaque.chimera$draw(lists[early ? FIRST : REST], mask);
        if (cutout != null) cutout.chimera$draw(lists[CUTOUT], mask);
        int waiting = lists[REST].count() - rest;
        int cutouts = lists[CUTOUT].count() - cut;
        int drawn = lists[FIRST].quads(before) + lists[REST].quads(rest) + lists[CUTOUT].quads(cut);
        if (drawn == 0) return;
        if (sections.remaining() < SECTION_BYTES) {
            sections = BufferUtils.createByteBuffer(2 * sections.capacity()).put(sections.flip());
        }
        if (owners.size() == first.length) {
            first = Arrays.copyOf(first, 2 * first.length);
            quads = Arrays.copyOf(quads, 2 * quads.length);
        }
        first[owners.size()] = early;
        quads[owners.size()] = drawn;
        owners.add(owner);
        long bounds = TerrainBounds.known(bounds(opaque, cutout));
        for (int side = 0; side < 2; side++) {
            sections.putFloat(x + edge(bounds, side, 0)).putFloat(y + edge(bounds, side, 1))
                    .putFloat(z + edge(bounds, side, 2));
        }
        sections.putInt(rest).putInt(waiting).putInt(cut).putInt(cutouts);
    }

    private static long bounds(TerrainBatches.Parameters opaque, TerrainBatches.Parameters cutout) {
        if (cutout == null || cutout.chimera$empty()) return opaque.chimera$bounds();
        return opaque.chimera$empty() ? cutout.chimera$bounds()
                : TerrainBounds.union(opaque.chimera$bounds(), cutout.chimera$bounds());
    }

    private static float edge(long bounds, int side, int axis) {
        return side == 0 ? TerrainBounds.low(bounds, axis) : TerrainBounds.high(bounds, axis);
    }

    int areas() {
        return areas;
    }

    int sections() {
        return owners.size();
    }

    Object owner(int section) {
        return owners.get(section);
    }

    /** Whether the section draws before the test. */
    boolean first(int section) {
        return first[section];
    }

    /** What the section draws in both layers. */
    int quads(int section) {
        return quads[section];
    }

    /** The section records, from the buffer's start to its position. */
    ByteBuffer records() {
        return sections;
    }

    /** The draws of {@code list}, from the buffer's start to its position. */
    ByteBuffer draws(int list) {
        return lists[list].commands();
    }

    int count(int list) {
        return lists[list].count();
    }

    int start(int list, int area) {
        return starts[list][area];
    }

    /** How many draws the area has in {@code list}. */
    int count(int list, int area) {
        return (area + 1 < areas ? starts[list][area + 1] : lists[list].count()) - starts[list][area];
    }
}
