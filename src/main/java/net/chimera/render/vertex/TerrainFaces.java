// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import net.chimera.config.ChimeraConfig;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Sorts a section's quads into Sodium's facing groups as the worker copies its mesh, each nearest block edge first, so
 * less is shaded only to be hidden. One order serves every view that sees a facing. Quads about one edge keep the
 * mesh's order: from afar a carpet's depth equals its floor's, and the later of two equals shows.
 */
public final class TerrainFaces {
    public interface Source {
        void chimera$beginFaces();
        TerrainFaces chimera$faces();
    }

    public interface Upload {
        int[] chimera$faceEnds();

        /** What the quads reach, as TerrainBounds packs it. */
        long chimera$bounds();
    }

    // Sodium's ModelQuadFacing order; some packs' emitter colours follow face order
    private static final byte EAST = 0, UP = 1, SOUTH = 2, WEST = 3, DOWN = 4, NORTH = 5, OTHER = 6;
    private static final int GROUPS = 7;
    /** The block edges along a facing, nearest first; OTHER uses one. */
    private static final int EDGES = 17;
    /** Rounds a plane to a block edge; the cut is at 7.5 texels, so no rounding parts a surface from its cover. */
    private static final float TO_EDGE = 17 / 32f;
    private static final int MARGIN = 3;
    public static final int ALL = (1 << GROUPS) - 1;
    /**
     * How far, as a cosine, a face must turn from the light to be left out. A pack's shadow map bends a block's face
     * back by 0.11 at most; a crop that sways far in the rain can lose some shadow.
     */
    private static final float TURNED = 0.2F;
    private final float[] positions = new float[12];
    /** Each quad's group and edge. */
    private byte[] places = new byte[256];
    private int size;
    /** Whether {@link #bounds} is wanted. */
    private boolean bounded;
    /** Whether some quads were written without {@link #vertex}, or nowhere, so where they stand is not known. */
    private boolean unseen;
    private float lowX, lowY, lowZ, highX, highY, highZ;

    /** Whether draws skip faces turned away; that also needs a pipeline that culls back faces. */
    public static boolean enabled() {
        return ChimeraConfig.get().terrainFaceCulling();
    }

    /** Starts a mesh, and measures what it reaches if {@code bounded}. */
    public void clear(boolean bounded) {
        size = 0;
        this.bounded = bounded;
        unseen = false;
        lowX = lowY = lowZ = Float.MAX_VALUE;
        highX = highY = highZ = -Float.MAX_VALUE;
    }

    /** What the quads {@link #copy} copied reach. */
    public long bounds() {
        return unseen || !bounded ? TerrainBounds.NONE : TerrainBounds.pack(lowX, lowY, lowZ, highX, highY, highZ);
    }

    /** Block and fluid writers pass section-local positions in winding order. */
    public void vertex(int index, float x, float y, float z) {
        int corner = index & 3;
        positions[corner * 3] = x;
        positions[corner * 3 + 1] = y;
        positions[corner * 3 + 2] = z;
        if (bounded) reach(x, y, z);
        if (corner == 3) {
            fillTo(index >> 2);
            places[size++] = place(facing());
        }
    }

    private void reach(float x, float y, float z) {
        if (x < lowX) lowX = x;
        if (x > highX) highX = x;
        if (y < lowY) lowY = y;
        if (y > highY) highY = y;
        if (z < lowZ) lowZ = z;
        if (z > highZ) highZ = z;
        // no comparison above catches a NaN
        if (Float.isNaN(x + y + z)) unseen = true;
    }

    // light-block quads bypass vertex()
    private void fillTo(int quad) {
        if (quad >= places.length) places = Arrays.copyOf(places, Math.max(quad + 1, 2 * places.length));
        unseen |= size < quad;
        while (size < quad) places[size++] = OTHER * EDGES;
    }

    private byte place(byte face) {
        if (face == OTHER) return OTHER * EDGES;
        float plane = positions[face % 3];
        float along = face < WEST ? plane : EDGES - 1 - plane;
        return (byte) (face * EDGES + EDGES - 1 - (int) (along + TO_EDGE));
    }

    private byte facing() {
        if (flat(0)) return winding(1, 2, EAST, WEST);
        if (flat(1)) return winding(2, 0, UP, DOWN);
        if (flat(2)) return winding(0, 1, SOUTH, NORTH);
        return OTHER;
    }

    private boolean flat(int axis) {
        float v = positions[axis];
        return v >= 0 && v <= 16 && v == positions[axis + 3] && v == positions[axis + 6]
                && v == positions[axis + 9];
    }

    /** Both triangles must agree; folded and degenerate quads stay in OTHER. */
    private byte winding(int u, int v, byte positive, byte negative) {
        float du = positions[u + 6] - positions[u];
        float dv = positions[v + 6] - positions[v];
        float first = (positions[u + 3] - positions[u]) * dv - (positions[v + 3] - positions[v]) * du;
        float second = du * (positions[v + 9] - positions[v]) - dv * (positions[u + 9] - positions[u]);
        if (first > 0 && second > 0) return positive;
        if (first < 0 && second < 0) return negative;
        return OTHER;
    }

    /** Copies quads grouped by facing, nearest first, and returns each group's exclusive end, in quads. */
    public int[] copy(ByteBuffer source, ByteBuffer target, int quadBytes) {
        int quads = source.remaining() / quadBytes;
        fillTo(quads);
        int[] starts = new int[GROUPS * EDGES];
        for (int i = 0; i < quads; i++) starts[places[i]]++;
        int[] ends = new int[GROUPS];
        int offset = 0;
        for (int i = 0; i < starts.length; i++) {
            int count = starts[i];
            starts[i] = offset;
            offset += count;
            ends[i / EDGES] = offset;
        }
        for (int i = 0; i < quads; i++) {
            int dest = starts[places[i]]++;
            target.put(target.position() + dest * quadBytes, source, source.position() + i * quadBytes, quadBytes);
        }
        return ends;
    }

    /** The groups a far light may reach; {@code light} points at it, and has length 1. */
    public static int towards(Vector3fc light) {
        int mask = 1 << OTHER;
        if (light.x() > -TURNED) mask |= 1 << EAST;
        if (light.y() > -TURNED) mask |= 1 << UP;
        if (light.z() > -TURNED) mask |= 1 << SOUTH;
        if (light.x() < TURNED) mask |= 1 << WEST;
        if (light.y() < TURNED) mask |= 1 << DOWN;
        if (light.z() < TURNED) mask |= 1 << NORTH;
        return mask;
    }

    /** Whether {@code faces} has the group of a block's faces on {@code side}. */
    public static boolean has(int faces, Direction side) {
        int group = switch (side) {
            case DOWN -> DOWN;
            case UP -> UP;
            case NORTH -> NORTH;
            case SOUTH -> SOUTH;
            case WEST -> WEST;
            case EAST -> EAST;
        };
        return (faces >> group & 1) != 0;
    }

    /** The groups visible from the camera's block, relative to the section's origin. */
    public static int mask(int x, int y, int z) {
        // Sodium's margin: view bobbing moves the drawn eye, and packs wave vertices
        int mask = 1 << OTHER;
        if (x > -MARGIN) mask |= 1 << EAST;
        if (y > -MARGIN) mask |= 1 << UP;
        if (z > -MARGIN) mask |= 1 << SOUTH;
        if (x < 16 + MARGIN) mask |= 1 << WEST;
        if (y < 16 + MARGIN) mask |= 1 << DOWN;
        if (z < 16 + MARGIN) mask |= 1 << NORTH;
        return mask;
    }
}
