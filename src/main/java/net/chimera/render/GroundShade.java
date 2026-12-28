// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3fc;

/**
 * Finds what stands wholly in the shade of solid ground, such as mobs in caves. All that it would shade lies in that
 * shade too, so the shadow map comes out the same without it.
 */
final class GroundShade {
    /** How many blocks towards the light the ground may begin. */
    static final int REACH = 24;
    /** The longest side of a box worth looking for a cover of, in blocks. */
    private static final int LARGEST = 16;

    @FunctionalInterface
    interface Ground {
        /** Whether a whole opaque block is there. */
        boolean solid(int x, int y, int z);

        /** Whether the block is under the open sky, where looking for a cover is seldom of use. */
        default boolean open(int x, int y, int z) {
            return false;
        }
    }

    static Ground of(BlockAndTintGetter level) {
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        return new Ground() {
            @Override
            public boolean solid(int x, int y, int z) {
                return level.getBlockState(at.set(x, y, z)).isSolidRender(level, at);
            }

            @Override
            public boolean open(int x, int y, int z) {
                return level.getBrightness(LightLayer.SKY, at.set(x, y, z)) == LightEngine.MAX_LEVEL;
            }
        };
    }

    private final Ground ground;
    /** The axis along which the light comes most, 0 to 2, and whether it comes from its high end. */
    private final int axis;
    private final boolean high;
    /** How far the light goes along each axis for a block along that one. */
    private final double[] slopes;
    /** The ground that casts shadows. */
    private final AABB drawn;

    /**
     * @param light towards the light, which is infinitely far
     * @param drawn all ground outside may be missing from the shadow map
     */
    GroundShade(Ground ground, Vector3fc light, AABB drawn) {
        this.ground = ground;
        this.drawn = drawn;
        axis = light.maxComponent();
        high = light.get(axis) > 0;
        slopes = new double[3];
        for (int i = 0; i < 3; i++) slopes[i] = light.get(i) / Math.abs(light.get(axis));
    }

    /** Whether some layer of solid blocks, square to the axis, stops all light that would reach {@code box}. */
    boolean covers(AABB box) {
        // also where a side is not a number
        if (!(Math.max(box.getXsize(), Math.max(box.getYsize(), box.getZsize())) <= LARGEST)) return false;
        if (ground.open(Mth.floor(box.minX), Mth.floor(box.maxY), Mth.floor(box.minZ))) return false;
        double[] low = {box.minX, box.minY, box.minZ};
        double[] top = {box.maxX, box.maxY, box.maxZ};
        int first = high ? (int) Math.ceil(top[axis]) : (int) Math.floor(low[axis]);
        for (int step = 0; step < REACH; step++) {
            if (stops(low, top, high ? first + step : first - step)) return true;
        }
        return false;
    }

    /** Whether the light passes the plane at {@code at} into solid blocks alone. */
    private boolean stops(double[] low, double[] top, int at) {
        double nearest = high ? at - top[axis] : low[axis] - at;
        double farthest = nearest + top[axis] - low[axis];
        int[] from = new int[3];
        int[] to = new int[3];
        for (int i = 0; i < 3; i++) {
            double shift = Math.min(nearest * slopes[i], farthest * slopes[i]);
            double other = Math.max(nearest * slopes[i], farthest * slopes[i]);
            from[i] = (int) Math.floor(low[i] + shift);
            to[i] = (int) Math.floor(top[i] + other);
        }
        from[axis] = to[axis] = high ? at : at - 1;
        for (int y = from[1]; y <= to[1]; y++) {
            for (int z = from[2]; z <= to[2]; z++) {
                for (int x = from[0]; x <= to[0]; x++) if (!ground.solid(x, y, z)) return false;
            }
        }
        return drawn.contains(from[0], from[1], from[2]) && drawn.contains(to[0], to[1], to[2]);
    }
}
