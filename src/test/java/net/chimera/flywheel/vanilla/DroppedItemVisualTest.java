// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.util.RandomSource;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/** The copies of a dropped stack lie where ItemEntityRenderer.renderMultipleFromCount puts them. */
final class DroppedItemVisualTest {
    private static final float DEPTH = 0.5F;

    @Test
    void theCopiesOfAFlatItemLieBehindEachOther() {
        for (boolean spread : new boolean[] {true, false}) {
            RandomSource random = RandomSource.create(7);
            Vector3f[] copies = DroppedItemVisual.offsets(5, false, DEPTH, spread, RandomSource.create(7));
            float depth = -0.09375F * 4 * 0.5F * DEPTH;
            for (int i = 0; i < 5; i++) {
                float x = i > 0 && spread ? (random.nextFloat() * 2 - 1) * 0.15F * 0.5F : 0;
                float y = i > 0 && spread ? (random.nextFloat() * 2 - 1) * 0.15F * 0.5F : 0;
                assertEquals(0, new Vector3f(x, y, depth).distance(copies[i]), 1e-6F);
                depth += 0.09375F * DEPTH;
            }
        }
    }

    @Test
    void theCopiesOfASolidItemStrayEveryWay() {
        RandomSource random = RandomSource.create(7);
        Vector3f[] copies = DroppedItemVisual.offsets(3, true, DEPTH, true, RandomSource.create(7));
        assertEquals(new Vector3f(), copies[0]);
        for (int i = 1; i < 3; i++) {
            assertEquals((random.nextFloat() * 2 - 1) * 0.15F, copies[i].x, 1e-6F);
            assertEquals((random.nextFloat() * 2 - 1) * 0.15F, copies[i].y, 1e-6F);
            assertEquals((random.nextFloat() * 2 - 1) * 0.15F, copies[i].z, 1e-6F);
        }
    }

    @Test
    void aFullerStackShowsMoreCopies() {
        int[][] amounts = {{1, 1}, {2, 2}, {16, 2}, {17, 3}, {32, 3}, {33, 4}, {48, 4}, {49, 5}, {64, 5}};
        for (int[] amount : amounts) assertEquals(amount[1], DroppedItemVisual.amount(amount[0]));
    }
}
