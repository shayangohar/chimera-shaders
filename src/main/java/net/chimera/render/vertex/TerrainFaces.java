// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import net.chimera.config.ChimeraConfig;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Sorts a section's quads into Sodium's facing groups as the worker copies its mesh. */
public final class TerrainFaces {
    public interface Source {
        void chimera$beginFaces(boolean enabled);
        TerrainFaces chimera$faces();
    }

    public interface Upload {
        int[] chimera$faceEnds();
    }

    // Sodium's ModelQuadFacing order; some packs' emitter colours follow face order
    private static final byte EAST = 0, UP = 1, SOUTH = 2, WEST = 3, DOWN = 4, NORTH = 5, OTHER = 6;
    private static final int GROUPS = 7;
    public static final int ALL = (1 << GROUPS) - 1;
    private static final int MARGIN = 3;
    private final float[] positions = new float[12];
    private byte[] faces = new byte[256];
    private int size;
    private boolean split;
    private int layer;

    /** Drawing also needs a pipeline that culls back faces. */
    public static boolean enabled() {
        return ChimeraConfig.get().terrainFaceCulling();
    }

    public void clear() {
        size = 0;
        split = false;
        layer = 0;
    }

    /** Cutouts keep the low seven groups. Direct light-block writes also land there. */
    public void splitLayers() {
        split = true;
    }

    public void solid(boolean solid) {
        layer = split && solid ? GROUPS : 0;
    }

    /** Selects one half of a split mesh, or both when drawing with the base program. */
    public static int layerMask(int faces, boolean split, boolean solid) {
        int solids = faces << GROUPS;
        return split ? (solid ? solids : faces) : faces | solids;
    }

    /** Block and fluid writers pass section-local positions in winding order. */
    public void vertex(int index, float x, float y, float z) {
        int corner = index & 3;
        positions[corner * 3] = x;
        positions[corner * 3 + 1] = y;
        positions[corner * 3 + 2] = z;
        if (corner == 3) {
            fillTo(index >> 2);
            faces[size++] = (byte) (layer + facing());
        }
    }

    // light-block quads bypass vertex()
    private void fillTo(int quad) {
        if (quad >= faces.length) faces = Arrays.copyOf(faces, Math.max(quad + 1, 2 * faces.length));
        while (size < quad) faces[size++] = OTHER;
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

    /** Copies quads grouped by facing and returns each group's exclusive end, in quads. */
    public int[] copy(ByteBuffer source, ByteBuffer target, int quadBytes) {
        int quads = source.remaining() / quadBytes;
        fillTo(quads);
        int[] ends = new int[split ? GROUPS * 2 : GROUPS];
        for (int i = 0; i < quads; i++) ends[faces[i]]++;
        int offset = 0;
        for (int i = 0; i < ends.length; i++) {
            int count = ends[i];
            ends[i] = offset;
            offset += count;
        }
        for (int i = 0; i < quads; i++) {
            int dest = ends[faces[i]]++;
            target.put(target.position() + dest * quadBytes, source, source.position() + i * quadBytes, quadBytes);
        }
        return ends;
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
