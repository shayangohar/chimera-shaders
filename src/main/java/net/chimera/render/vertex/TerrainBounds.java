// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

/**
 * What a section's quads reach from its corner, packed in a long: six counts of sixteenths of a block, rounded
 * outward. {@link #NONE} is for a mesh whose vertices were not all seen.
 */
public final class TerrainBounds {
    public static final long NONE = 0;
    private static final int BITS = 10;
    private static final int MASK = (1 << BITS) - 1;
    private static final int PER_BLOCK = 16;
    /** The vertex format reaches from 12 blocks below a section to 4 above it. */
    private static final int BELOW = 16;
    private static final long WHOLE = pack(new float[]{-BELOW, -BELOW, -BELOW}, new float[]{2 * BELOW, 2 * BELOW,
            2 * BELOW});

    private TerrainBounds() {}

    /** The least and most positions on each axis. */
    public static long pack(float[] low, float[] high) {
        long packed = 0;
        for (int axis = 0; axis < 3; axis++) {
            int least = (int) Math.floor((low[axis] + BELOW) * PER_BLOCK);
            int most = (int) Math.ceil((high[axis] + BELOW) * PER_BLOCK);
            packed |= (long) Math.clamp(least, 0, MASK) << axis * BITS;
            packed |= (long) Math.clamp(most, 0, MASK) << (axis + 3) * BITS;
        }
        return packed;
    }

    /** Both together, where one of them has quads to draw; unknown when either is. */
    public static long union(long a, long b) {
        if (a == NONE || b == NONE) return NONE;
        long packed = 0;
        for (int field = 0; field < 6; field++) {
            int shift = field * BITS;
            long one = a >> shift & MASK;
            long two = b >> shift & MASK;
            packed |= (field < 3 ? Math.min(one, two) : Math.max(one, two)) << shift;
        }
        return packed;
    }

    /** All a vertex can reach, in place of unknown bounds. */
    public static long known(long bounds) {
        return bounds == NONE ? WHOLE : bounds;
    }

    public static float low(long bounds, int axis) {
        return at(bounds, axis);
    }

    public static float high(long bounds, int axis) {
        return at(bounds, axis + 3);
    }

    private static float at(long bounds, int field) {
        return (bounds >> field * BITS & MASK) / (float) PER_BLOCK - BELOW;
    }
}
