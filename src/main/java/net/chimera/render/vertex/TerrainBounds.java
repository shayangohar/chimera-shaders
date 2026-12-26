// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

/**
 * What a section's quads reach from its corner, packed in a long as hidden_terrain/test.comp reads it: the least x, y
 * and z in the low word and the most in the high one, in eighths of a block above -16, rounded outward.
 */
public final class TerrainBounds {
    /** Not known: a mesh built without them, with no quads, or with some that could be anywhere. */
    public static final long NONE = 0;
    /** A field and a spare bit above it, for {@link #union}. */
    private static final int SPACING = 10;
    private static final int MOST = (1 << SPACING - 1) - 1;
    private static final int PER_BLOCK = 8;
    private static final int BELOW = 16;
    /** Where the vertex format begins and ends; a position outside it wraps round. */
    private static final float FORMAT_LOW = -12;
    private static final float FORMAT_HIGH = 20;
    /** All that a vertex can reach, wrapped or not. */
    private static final long WHOLE = words(-BELOW, -BELOW, -BELOW, 2 * BELOW, 2 * BELOW, 2 * BELOW);
    private static final long LOW_WORD = 0xFFFFFFFFL;
    private static final long SPARE = 0x20080200L << 32 | 0x20080200L;

    private TerrainBounds() {}

    static long pack(float lowX, float lowY, float lowZ, float highX, float highY, float highZ) {
        // the first comparison fails for a mesh without vertices
        boolean inside = lowX <= highX && lowX >= FORMAT_LOW && lowY >= FORMAT_LOW && lowZ >= FORMAT_LOW
                && highX < FORMAT_HIGH && highY < FORMAT_HIGH && highZ < FORMAT_HIGH;
        return inside ? words(lowX, lowY, lowZ, highX, highY, highZ) : NONE;
    }

    private static long words(float lowX, float lowY, float lowZ, float highX, float highY, float highZ) {
        long low = down(lowX) | down(lowY) << SPACING | down(lowZ) << 2 * SPACING;
        long high = up(highX) | up(highY) << SPACING | up(highZ) << 2 * SPACING;
        return high << 32 | low;
    }

    private static long down(float at) {
        return Math.clamp((long) Math.floor((at + BELOW) * PER_BLOCK), 0, MOST);
    }

    private static long up(float at) {
        return Math.clamp((long) Math.ceil((at + BELOW) * PER_BLOCK), 0, MOST);
    }

    /** What two meshes reach together, neither of them {@link #NONE}. */
    public static long union(long a, long b) {
        // each field's spare bit stays where a's is no less than b's, and then covers the field
        long least = (a | SPARE) - b & SPARE;
        long larger = least - (least >>> SPACING - 1);
        long low = b & larger | a & ~larger;
        long high = a & larger | b & ~larger;
        return low & LOW_WORD | high & ~LOW_WORD;
    }

    /** The bounds, or for unknown ones all that a vertex can reach. */
    public static long known(long bounds) {
        return bounds == NONE ? WHOLE : bounds;
    }
}
