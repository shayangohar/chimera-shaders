// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

final class GroundShadeTest {
    private static final Vector3f NOON = new Vector3f(0, 1, 0);
    private static final Vector3f MORNING = new Vector3f(0.89F, 0.38F, 0.27F).normalize();
    private static final Vector3f EVENING = new Vector3f(-0.95F, 0.3F, 0.1F).normalize();
    private static final AABB ALL = new AABB(-1e6, -1e6, -1e6, 1e6, 1e6, 1e6);
    /** A mob's box as vanilla pads it, on the floor of the cave. */
    private static final AABB MOB = new AABB(-0.3, 40, -0.3, 0.3, 41.95, 0.3).inflate(0.5);

    /** A room of seven blocks by seven and four high, in ground that ends at 64. */
    private static boolean cave(int x, int y, int z) {
        boolean room = Math.abs(x) <= 3 && Math.abs(z) <= 3 && y >= 40 && y < 44;
        return y < 64 && !room;
    }

    private static boolean covers(GroundShade.Ground ground, Vector3f light, AABB box) {
        return new GroundShade(ground, light, ALL).covers(box);
    }

    @Test
    void aMobInACaveIsCoveredWhereverTheLightStands() {
        for (Vector3f light : new Vector3f[] {NOON, MORNING, EVENING}) {
            assertTrue(covers(GroundShadeTest::cave, light, MOB), light.toString());
        }
    }

    @Test
    void aMobOnTheGroundIsNot() {
        for (Vector3f light : new Vector3f[] {NOON, MORNING, EVENING}) {
            assertFalse(covers(GroundShadeTest::cave, light, MOB.move(0, 24, 0)), light.toString());
        }
    }

    @Test
    void aShaftLetsTheLightInFromItsOwnSideAlone() {
        GroundShade.Ground shaft = (x, y, z) -> cave(x, y, z) && !(x == 0 && z == 0 && y >= 44);
        assertFalse(covers(shaft, NOON, MOB));
        assertTrue(covers(shaft, MORNING, MOB));
    }

    @Test
    void aRoofHasToReachAsFarAsTheLightComesIn() {
        GroundShade.Ground small = (x, y, z) -> y == 44 && Math.abs(x) <= 2 && Math.abs(z) <= 2;
        assertTrue(covers(small, NOON, MOB));
        assertFalse(covers(small, MORNING, MOB));
    }

    @Test
    void groundThatMayNotBeDrawnCoversNothing() {
        AABB drawn = new AABB(-20, 0, -20, 20, 43, 20);
        assertFalse(new GroundShade(GroundShadeTest::cave, NOON, drawn).covers(MOB));
        assertTrue(new GroundShade(GroundShadeTest::cave, NOON, drawn.expandTowards(0, 5, 0)).covers(MOB));
    }

    /** Follows light from all over the box through ground full of holes. */
    @Test
    void noLightReachesWhatIsCovered() {
        Random random = new Random(5);
        int covered = 0;
        for (int i = 0; i < 40_000; i++) {
            int seed = random.nextInt();
            GroundShade.Ground ground = (x, y, z) -> solid(seed, x, y, z);
            Vector3f light = new Vector3f(random.nextFloat() * 2 - 1, random.nextFloat() * 2 - 1,
                    random.nextFloat() * 2 - 1).normalize();
            AABB box = AABB.ofSize(MOB.getCenter().add(random.nextDouble(), random.nextDouble(), random.nextDouble()),
                    random.nextDouble() * 2, random.nextDouble() * 3, random.nextDouble() * 2);
            if (!covers(ground, light, box)) continue;
            covered++;
            for (int ray = 0; ray < 30; ray++) {
                double[] from = {within(random, box.minX, box.maxX), within(random, box.minY, box.maxY),
                        within(random, box.minZ, box.maxZ)};
                assertTrue(stopped(ground, from, light), () -> "light " + light + " reaches " + box);
            }
        }
        assertTrue(covered > 1000, covered + " covered");
    }

    /** Often one of the box's own sides, where a cover would first be too small. */
    private static double within(Random random, double low, double high) {
        return switch (random.nextInt(4)) {
            case 0 -> low;
            case 1 -> high;
            default -> low + random.nextDouble() * (high - low);
        };
    }

    /** Whole in most places, with a hole in one block of forty. */
    private static boolean solid(int seed, int x, int y, int z) {
        int hash = (x * 73856093 ^ y * 19349663 ^ z * 83492791 ^ seed) * 0x9E3779B9;
        return (hash >>> 8) % 40 != 0;
    }

    /** Whether light from {@code from} towards the light's source meets a solid block, going from block to block. */
    private static boolean stopped(GroundShade.Ground ground, double[] from, Vector3f light) {
        int[] at = new int[3];
        double[] next = new double[3];
        for (int i = 0; i < 3; i++) {
            at[i] = (int) Math.floor(from[i]);
            double to = light.get(i) > 0 ? at[i] + 1 - from[i] : from[i] - at[i];
            next[i] = to / Math.abs(light.get(i));
        }
        for (int step = 0; step < 200; step++) {
            int axis = next[0] < next[1] ? next[0] < next[2] ? 0 : 2 : next[1] < next[2] ? 1 : 2;
            at[axis] += light.get(axis) > 0 ? 1 : -1;
            next[axis] += 1 / Math.abs((double) light.get(axis));
            if (ground.solid(at[0], at[1], at[2])) return true;
        }
        return false;
    }
}
