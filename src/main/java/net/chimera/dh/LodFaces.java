// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import java.util.Arrays;
import net.chimera.render.vertex.TerrainFaces;
import net.minecraft.core.Direction;
import org.lwjgl.system.MemoryUtil;

/**
 * Which of a buffer's quads can face a camera. Distant Horizons writes a section's faces direction by direction and
 * each direction plane by plane, with the block models last, so those turned away are a few whole runs.
 */
final class LodFaces {
    /** Takes quads that follow each other. */
    interface Run {
        void add(int first, int quads);
    }

    /** Down, up, north, south, west and east; block models count as one more. */
    private static final int DIRECTIONS = 6;
    private static final int MODEL = 8;
    /** Of a section, each way. */
    private static final int COLUMNS = 64;
    /** How far a face may be drawn from its plane, in blocks: fluids lie up to one lower, and packs have them wave. */
    private static final float SLACK = 1.5F;

    private final int quads;
    private int count;
    /** The first quad on each plane, and the first block model at the end. */
    private int[] firsts = new int[64];
    /** Where each lies along its direction's axis, in blocks from the section's corner. */
    private int[] planes = new int[64];
    /** Each direction's first plane, and the end of the last one's. */
    private final int[] directions = new int[DIRECTIONS + 1];
    /** How many blocks each way the section goes on from its corner. */
    private int width;
    private float low = Float.MAX_VALUE;
    private float high;

    private LodFaces(int quads) {
        this.quads = quads;
    }

    /** Null when the quads come in another order, so that all have to be drawn. */
    static LodFaces of(long records, int quads) {
        LodFaces faces = new LodFaces(quads);
        int direction = 0;
        int quad = 0;
        for (; quad < quads; quad++) {
            long at = records + (long) quad * LodPages.QUAD_BYTES;
            int bits = MemoryUtil.memGetInt(at + 28);
            if ((bits >> 8 & MODEL) != 0) break;
            int own = bits >> 8 & 7;
            faces.reach(at);
            if (own < direction || own >= DIRECTIONS) return null;
            while (direction < own) faces.directions[++direction] = faces.count;
            int plane = own < 2 ? MemoryUtil.memGetInt(at) >>> 16
                    : (MemoryUtil.memGetInt(own < 4 ? at + 4 : at) & 0xFFFF) << (bits >> 16 & 31);
            boolean another = faces.count == faces.directions[own];
            if (!another && plane < faces.planes[faces.count - 1]) return null;
            if (another || plane != faces.planes[faces.count - 1]) faces.add(quad, plane);
        }
        while (direction < DIRECTIONS) faces.directions[++direction] = faces.count;
        faces.add(quad, 0);
        for (; quad < quads; quad++) faces.reach(records + (long) quad * LodPages.QUAD_BYTES);
        faces.firsts = Arrays.copyOf(faces.firsts, faces.count);
        faces.planes = Arrays.copyOf(faces.planes, faces.count);
        return faces;
    }

    private void reach(long quad) {
        int bits = MemoryUtil.memGetInt(quad + 28);
        width = Math.max(width, COLUMNS << (bits >> 16 & 31));
        int bottom = MemoryUtil.memGetInt(quad) >>> 16;
        low = Math.min(low, bottom);
        boolean upright = (bits >> 8 & MODEL) == 0 && (bits >> 8 & 7) > 1;
        high = Math.max(high, upright ? bottom + (MemoryUtil.memGetInt(quad + 8) >>> 16) : bottom);
    }

    int quads() {
        return quads;
    }

    /** The lowest and highest that a quad's own place lies, and how far a section goes on from its corner. */
    float low() {
        return low;
    }

    float high() {
        return high;
    }

    int width() {
        return width;
    }

    /** Whether block models are among the quads, which can reach out of their blocks. */
    boolean models() {
        return firsts[count - 1] < quads;
    }

    private void add(int quad, int plane) {
        if (count == firsts.length) {
            firsts = Arrays.copyOf(firsts, count * 2);
            planes = Arrays.copyOf(planes, count * 2);
        }
        firsts[count] = quad;
        planes[count++] = plane;
    }

    /**
     * The quads that a camera at x, y and z, in blocks from the section's corner, may see the front of.
     *
     * @param blank tops and bottoms less than this many blocks above or below the camera don't show; minus infinity
     *         where they may show wherever they are
     */
    void facing(float x, float y, float z, float blank, Run run) {
        int first = 0;
        int end = 0;
        for (int direction = 0; direction <= DIRECTIONS; direction++) {
            int from = directions[direction];
            int to = count;
            if (direction < DIRECTIONS) {
                float eye = direction < 2 ? y : direction < 4 ? z : x;
                float slack = direction < 2 ? SLACK - blank : SLACK;
                to = directions[direction + 1];
                // odd ones face up, south and east, and so show from beyond their planes
                if ((direction & 1) != 0) to = past(from, to, eye + slack);
                else from = past(from, to, eye - slack);
            }
            from = firsts[from];
            to = to == count ? quads : firsts[to];
            if (from == to) continue;
            if (from != end) {
                if (end > first) run.add(first, end - first);
                first = from;
            }
            end = to;
        }
        if (end > first) run.add(first, end - first);
    }

    /** The quads on the sides that {@code faces} has ({@link TerrainFaces}), and the block models. */
    void towards(int faces, Run run) {
        int first = 0;
        for (int direction = 0; direction < DIRECTIONS; direction++) {
            // Distant Horizons numbers them as the game does
            if (TerrainFaces.has(faces, Direction.from3DDataValue(direction))) continue;
            int from = firsts[directions[direction]];
            if (from > first) run.add(first, from - first);
            first = firsts[directions[direction + 1]];
        }
        if (quads > first) run.add(first, quads - first);
    }

    /** The first of the planes from low to high that lies farther along than {@code at}. */
    private int past(int low, int high, float at) {
        while (low < high) {
            int middle = low + high >>> 1;
            if (planes[middle] > at) high = middle;
            else low = middle + 1;
        }
        return low;
    }
}
