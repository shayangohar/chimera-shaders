// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

final class LodAtlasTest {
    @Test
    void aTilesLevelsAreMeansOfFourTexels() {
        // two tiles of 4x4: one plain, one in quarters
        int[] tiles = new int[32];
        for (int i = 0; i < 16; i++) tiles[i] = 0x80402010;
        for (int i = 0; i < 16; i++) tiles[16 + i] = (i / 4 < 2 ? 0 : 2) + (i % 4 < 2 ? 0 : 1);
        int[] half = LodAtlas.halved(tiles, 4);
        assertArrayEquals(new int[]{0x80402010, 0x80402010, 0x80402010, 0x80402010, 0, 1, 2, 3}, half);
        assertArrayEquals(new int[]{0x80402010, 0x80402010, 0, 1, 0x80402010, 0x80402010, 2, 3},
                LodAtlas.sideBySide(half, 2, 2));
        // each byte on its own, rounded
        assertArrayEquals(new int[]{0x02000180}, LodAtlas.halved(new int[]{0x02000300, 0x010000FF, 0x02000100,
                0x030001FF}, 2));
    }
}
