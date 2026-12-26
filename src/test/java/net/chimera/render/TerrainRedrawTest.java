// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TerrainRedrawTest {
    @AfterEach
    void forget() {
        TerrainRedraw.forget();
        assertEquals(0, TerrainRedraw.commands());
    }

    @Test
    void partsTogetherAreEveryCommandOfEveryAreaOnce() {
        int[] areas = {1, 63, 700, 5, 64};
        for (int count : areas) TerrainRedraw.keep(null, count, ByteBuffer.allocate(count * TerrainBatches.STRIDE));
        assertEquals(833, TerrainRedraw.commands());
        int[][] drawn = new int[areas.length][];
        for (int area = 0; area < areas.length; area++) drawn[area] = new int[areas[area]];
        for (int part = 0; part < DepthFirstPlan.PARTS; part++) {
            TerrainRedraw.drawPart(part, DepthFirstPlan.PARTS);
            int commands = 0;
            for (int area = 0; area < areas.length; area++) {
                int[] range = TerrainRedraw.ranges().get(area);
                for (int i = range[0]; i < range[1]; i++, commands++) drawn[area][i]++;
            }
            assertEquals(TerrainRedraw.commands(), commands);
        }
        for (int[] area : drawn) assertTrue(Arrays.stream(area).allMatch(times -> times == 1));
    }
}
