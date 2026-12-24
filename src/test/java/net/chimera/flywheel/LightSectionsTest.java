// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Arrays;
import net.minecraft.core.SectionPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

final class LightSectionsTest {
    private final LightSections light = new LightSections();
    /** Added to every block's light, to tell a later reading from an earlier one. */
    private int brighter;
    /** Light and solidity that differ from block to block, so a misplaced block reads wrong. */
    private final LightSections.Source level = (x, y, z) -> x + 3 * y + 5 * z + brighter & 15
            | (7 * x + y + 2 * z & 15) << 4 | ((x + 2 * y + 3 * z) % 7 == 0 ? LightSections.SOLID : 0);

    @AfterEach
    void free() {
        light.delete();
    }

    private static LongSet sections(long... sections) {
        return new LongOpenHashSet(sections);
    }

    /** A section's place as the shaders find it, by y, x, then z; -1 where the table has none. */
    private int place(int x, int y, int z) {
        return place(0, x, y, z);
    }

    /** As the place above, in the scene whose table starts at {@code at}. */
    private int place(int at, int x, int y, int z) {
        int[] table = light.table();
        for (int coordinate : new int[] {y, x, z}) {
            int index = coordinate - table[at];
            if (index < 0 || index >= table[at + 1]) return -1;
            at = table[at + 2 + index];
            if (at == 0) return -1;
        }
        return at - 1;
    }

    private int lightAt(int place, int x, int y, int z) {
        assertTrue(place >= 0, "the section has a place");
        return MemoryUtil.memGetByte(light.data() + (long) place * LightSections.SECTION_BYTES
                + LightSections.SOLID_BYTES + x + z * 18 + y * 324) & 0xFF;
    }

    private boolean solidAt(int place, int x, int y, int z) {
        assertTrue(place >= 0, "the section has a place");
        int index = x + z * 18 + y * 324;
        return (MemoryUtil.memGetInt(light.data() + (long) place * LightSections.SECTION_BYTES + index / 32 * 4L)
                >>> index % 32 & 1) != 0;
    }

    @Test
    void noSectionsIsAnEmptyTable() {
        assertArrayEquals(new int[] {0, 0}, light.table());
        light.prepare(level);
        assertEquals(-1, place(0, 0, 0));
        assertEquals(0, light.dataBytes());
    }

    @Test
    void theTableFindsEachSectionAndNoOther() {
        light.request(sections(SectionPos.asLong(2, -1, 5), SectionPos.asLong(2, -1, 7), SectionPos.asLong(-3, 4, 0),
                SectionPos.asLong(-1, 4, 0)));
        long before = light.version();
        light.prepare(level);
        assertNotEquals(before, light.version());
        int[] places = {place(2, -1, 5), place(2, -1, 7), place(-3, 4, 0), place(-1, 4, 0)};
        Arrays.sort(places);
        assertArrayEquals(new int[] {0, 1, 2, 3}, places, "a place each");
        assertEquals(4L * LightSections.SECTION_BYTES, light.dataBytes());
        assertEquals(-1, place(2, -1, 6), "between two in the same row");
        assertEquals(-1, place(-2, 4, 0), "between two rows");
        assertEquals(-1, place(2, 0, 5), "a layer between the two that hold sections");
        assertEquals(-1, place(2, -1, 8), "past the end of a row");
        assertEquals(-1, place(2, -2, 5), "below the lowest layer");
        assertEquals(-1, place(-3, -1, 5), "another layer's column");
    }

    @Test
    void aShipsSectionsAreFoundInATableOfTheirOwn() {
        int plot = 1_280_000;
        LongSet wanted = sections(SectionPos.asLong(0, 4, 0), SectionPos.asLong(plot - 1, 4, plot + 2));
        light.request(wanted);
        light.prepare(Fixtures.withShip(level, 3, plot));
        int ship = light.start(3);
        assertTrue(place(0, 4, 0) >= 0);
        assertTrue(place(ship, -1, 4, 2) >= 0);
        assertNotEquals(place(0, 4, 0), place(ship, -1, 4, 2));
        assertEquals(level.at((plot - 1 << 4) + 2, 66, (plot + 2 << 4) + 2) & 0xFF,
                lightAt(place(ship, -1, 4, 2), 3, 3, 3), "read where the ship's blocks are stored");
        assertEquals(-1, place(plot - 1, 4, plot + 2), "not among the level's");
        assertEquals(-1, place(ship, 0, 4, 0), "nor the level's among the ship's");
        assertEquals(-1, place(light.start(4), 0, 4, 0), "another ship has none");
        assertTrue(light.table().length < 64, "the table does not span the distance: " + light.table().length);
    }

    @Test
    void aShipNumberedAnewIsFoundUnderItsNewNumber() {
        int plot = 1_280_000;
        LongSet wanted = sections(SectionPos.asLong(plot, 4, plot));
        light.request(wanted);
        light.prepare(Fixtures.withShip(level, 2, plot));
        light.request(wanted);
        light.prepare(Fixtures.withShip(level, 1, plot));
        assertTrue(place(light.start(1), 0, 4, 0) >= 0);
        assertEquals(-1, place(light.start(2), 0, 4, 0));
        long before = light.version();
        light.request(wanted);
        light.prepare(Fixtures.withShip(level, 1, plot));
        assertEquals(before, light.version(), "nothing to copy to the GPU again");
    }

    @Test
    void aShipAloneLeavesTheLevelsTableEmpty() {
        int plot = 1_280_000;
        light.request(sections(SectionPos.asLong(plot, 4, plot)));
        light.prepare(Fixtures.withShip(level, 1, plot));
        assertEquals(-1, place(0, 4, 0));
        assertTrue(light.start(1) > 0, "0 is the level's");
        assertTrue(place(light.start(1), 0, 4, 0) >= 0);
    }

    @Test
    void aSectionHoldsItsBlocksAndItsNeighboursEdges() {
        light.request(sections(SectionPos.asLong(1, -2, 3)));
        light.prepare(level);
        int place = place(1, -2, 3);
        // in the section's data a block is one further along each axis than in the section
        for (int[] at : new int[][] {{0, 0, 0}, {17, 17, 17}, {1, 1, 1}, {16, 1, 9}, {5, 17, 0}, {11, 6, 14}}) {
            int x = 16 - 1 + at[0];
            int y = -32 - 1 + at[1];
            int z = 48 - 1 + at[2];
            assertEquals(level.at(x, y, z) & 0xFF, lightAt(place, at[0], at[1], at[2]),
                    "light at " + x + " " + y + " " + z);
            assertEquals((level.at(x, y, z) & LightSections.SOLID) != 0, solidAt(place, at[0], at[1], at[2]),
                    "solid at " + x + " " + y + " " + z);
        }
    }

    @Test
    void aDroppedSectionsPlaceIsTakenByTheNext() {
        light.request(sections(SectionPos.asLong(0, 0, 0), SectionPos.asLong(1, 0, 0)));
        light.prepare(level);
        int dropped = place(1, 0, 0);
        light.request(sections(SectionPos.asLong(0, 0, 0)));
        long before = light.version();
        light.prepare(level);
        assertEquals(-1, place(1, 0, 0));
        assertNotEquals(before, light.version(), "the table changed");
        light.request(sections(SectionPos.asLong(0, 0, 0), SectionPos.asLong(0, 9, 0)));
        light.prepare(level);
        assertEquals(dropped, place(0, 9, 0));
        assertEquals(level.at(-1, 143, -1) & 0xFF, lightAt(dropped, 0, 0, 0));
        assertEquals(2L * LightSections.SECTION_BYTES, light.dataBytes());
    }

    @Test
    void aLightUpdateRereadsTheSectionsThatHoldItsEdge() {
        light.request(sections(SectionPos.asLong(0, 0, 0), SectionPos.asLong(4, 0, 0)));
        light.prepare(level);
        int near = place(0, 0, 0);
        int far = place(4, 0, 0);
        int nearBefore = lightAt(near, 3, 3, 3);
        int farBefore = lightAt(far, 3, 3, 3);
        brighter = 1;
        long before = light.version();
        light.prepare(level);
        assertEquals(before, light.version(), "nothing was reported");
        assertEquals(nearBefore, lightAt(near, 3, 3, 3));
        // the section diagonally next to the first
        light.updated(SectionPos.asLong(-1, 1, 1));
        light.prepare(level);
        assertNotEquals(before, light.version());
        assertEquals(nearBefore + 1 & 15 | nearBefore & 0xF0, lightAt(near, 3, 3, 3), "a neighbour holds its edge");
        assertEquals(farBefore, lightAt(far, 3, 3, 3), "too far to hold any of it");
        assertTrue(place(-1, 1, 1) < 0, "the updated section itself was never asked for");
    }
}
