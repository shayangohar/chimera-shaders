// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import org.lwjgl.system.MemoryUtil;

import java.util.List;
import java.util.stream.Stream;

/**
 * Fills the elements a family format adds to its host prefix, which no VertexConsumer call can reach, as Iris's
 * extended formats carry them. Polygons are grouped from the builder's first vertex; a partial polygon keeps its
 * defaults. Corners are offsets from the arena's base, since the arena moves when it grows.
 */
public final class FamilyVertexWriter {
    private static final List<String> REQUIRED_ELEMENTS =
            List.of("Position", "UV0", "EntityIds", "MidTexCoord", "Tangent");
    private static final int DEFAULT_APPENDED_NORMAL = ChimeraEntityVertexData.pack(0.0f, 1.0f, 0.0f, 0.0f);
    // particles carry only the move, with no material inputs
    private static final List<Layout> LAYOUTS = Stream.concat(ChimeraVertexFormats.families().stream()
                    .flatMap(family -> Stream.of(family, ChimeraVertexFormats.family(family, true)))
                    .filter(format -> format.getElementAttributeNames().containsAll(REQUIRED_ELEMENTS)),
            Stream.of(ChimeraVertexFormats.MOVING_PARTICLE)).map(Layout::new).toList();

    /** A family format's offsets, found once per format. */
    private static final class Layout {
        final VertexFormat format;
        final int position;
        final int uv;
        /** -1 on a particle layout. */
        final int normal;
        /** -1, as are midTexCoord and tangent, on the moving particle layout. */
        final int entityIds;
        final int midTexCoord;
        final int tangent;
        /** -1 unless the pack loaded for DLSS. */
        final int motionDelta;
        final boolean appendsNormal;
        final boolean levelFaceNormal;
        final int ownElements;

        Layout(VertexFormat format) {
            this.format = format;
            this.position = offset(format, "Position");
            this.uv = offset(format, "UV0");
            this.normal = offset(format, "Normal");
            this.entityIds = offset(format, "EntityIds");
            this.midTexCoord = offset(format, "MidTexCoord");
            this.tangent = offset(format, "Tangent");
            this.motionDelta = offset(format, "MotionDelta");
            this.appendsNormal = ChimeraVertexFormats.appendsNormal(format);
            this.levelFaceNormal = ChimeraVertexFormats.takesFaceNormal(format, true);
            this.ownElements = mask(format, "EntityIds") | mask(format, "MidTexCoord") | mask(format, "Tangent")
                    | (appendsNormal ? mask(format, "Normal") : 0)
                    | mask(format, "MotionDelta");
        }
    }

    private final int position;
    private final int uv;
    private final int normal;
    private final int entityIds;
    private final int midTexCoord;
    private final int tangent;
    private final int motionDelta;
    private final boolean appendsNormal;
    private final boolean levelFaceNormal;
    private final int ownElements;
    /** 0 in modes with no polygons to fill. */
    private final int polygonSize;
    /** Quads of a layout with material inputs. */
    private final boolean materialQuads;
    private final boolean entityQuads;
    private final boolean blocks;
    private final ObjectMotionHistory history;

    private final long[] corners = new long[4];
    private int cornerCount;
    private final float[] x = new float[4];
    private final float[] y = new float[4];
    private final float[] z = new float[4];
    private final float[] u = new float[4];
    private final float[] v = new float[4];
    private final float[] faceNormal = new float[3];
    // each corner's owner and place in its vertex order, taken when it starts, as the next owner may fill it
    private final ObjectMotionHistory.Track[] tracks = new ObjectMotionHistory.Track[4];
    private final int[] ordinals = new int[4];
    private final float[] moved = new float[3];

    private FamilyVertexWriter(Layout layout, VertexFormat.Mode mode, ObjectMotionHistory history) {
        this.position = layout.position;
        this.uv = layout.uv;
        this.normal = layout.normal;
        this.entityIds = layout.entityIds;
        this.midTexCoord = layout.midTexCoord;
        this.tangent = layout.tangent;
        this.motionDelta = layout.motionDelta;
        this.appendsNormal = layout.appendsNormal;
        this.levelFaceNormal = layout.levelFaceNormal;
        this.ownElements = layout.ownElements;
        this.polygonSize = switch (mode) {
            case QUADS -> 4;
            case TRIANGLES -> 3;
            default -> 0;
        };
        this.history = history;
        this.materialQuads = polygonSize == 4 && midTexCoord >= 0;
        this.blocks = ChimeraVertexFormats.withoutMotion(layout.format) == ChimeraVertexFormats.EXTENDED_BLOCK;
        this.entityQuads = polygonSize == 4
                && ChimeraVertexFormats.withoutMotion(layout.format) == ChimeraVertexFormats.EXTENDED_ENTITY;
    }

    /** Null unless {@code format} is a family format (by identity). */
    public static FamilyVertexWriter forBuilder(VertexFormat format, VertexFormat.Mode mode) {
        return forBuilder(format, mode, ObjectMotionHistory.shared());
    }

    static FamilyVertexWriter forBuilder(VertexFormat format, VertexFormat.Mode mode, ObjectMotionHistory history) {
        for (Layout layout : LAYOUTS) {
            if (layout.format == format) return new FamilyVertexWriter(layout, mode, history);
        }
        return null;
    }

    /**
     * Mask bits the builder must not wait for. Clear them just before it checks a vertex, since it resets its
     * pending set after the vertex starts.
     */
    public int ownElements() {
        return ownElements;
    }

    /** EntityIds: three shorts and a zero one, low address first. */
    public static long ids(int entityId, int blockEntityId, int itemId) {
        return entityId & 0xFFFFL | (blockEntityId & 0xFFFFL) << 16 | (itemId & 0xFFFFL) << 32;
    }

    /**
     * The reserved bytes are stale, so this writes defaults. Call {@link #fillCompletePolygon} first, so a vertex
     * never joins a complete polygon. {@code owner} is the entity, block entity or particle drawing, or null.
     */
    public void startVertex(long base, long vertex, int entityId, int blockEntityId, int itemId, Object owner) {
        if (entityIds >= 0) {
            MemoryUtil.memPutLong(vertex + entityIds, ids(entityId, blockEntityId, itemId));
            MemoryUtil.memPutLong(vertex + midTexCoord, 0L);
            MemoryUtil.memPutInt(vertex + tangent, ChimeraEntityVertexData.FLAT_TANGENT);
        }
        if (appendsNormal) MemoryUtil.memPutInt(vertex + normal, DEFAULT_APPENDED_NORMAL);
        if (motionDelta >= 0) MemoryUtil.memPutLong(vertex + motionDelta, 0L);
        if (polygonSize == 0) return;
        if (motionDelta >= 0) {
            ObjectMotionHistory.Track track = history.track(owner);
            tracks[cornerCount] = track;
            ordinals[cornerCount] = track == null ? -1 : track.nextOrdinal();
        }
        corners[cornerCount++] = vertex - base;
    }

    /** Whether a {@link ModelShape} may come next: in the widened entity layout, with no quad begun. */
    public boolean takesShapes() {
        return entityQuads && cornerCount == 0;
    }

    /** Where vertices take their moves from, or null in a layout without them. */
    public ObjectMotionHistory moves() {
        return motionDelta >= 0 ? history : null;
    }

    /** Whether it writes the widened block layout, which the pack's terrain programs draw too. */
    public boolean writesBlocks() {
        return blocks;
    }

    /** Whether {@link #fillCompletePolygon} has a polygon to fill, so a caller can skip sampling its arguments. */
    public boolean polygonComplete() {
        return polygonSize != 0 && cornerCount >= polygonSize;
    }

    /**
     * Waits for every corner; {@code renderingLevel} decides whether a quad takes its face normal. Without
     * {@code tangents}, no program reads the tangent, so it keeps its default.
     */
    public void fillCompletePolygon(long base, boolean renderingLevel, boolean tangents) {
        if (!polygonComplete()) return;
        cornerCount = 0;
        if (materialQuads && fillQuad(base, renderingLevel, tangents)) return;
        float midU = 0.0f;
        float midV = 0.0f;
        for (int corner = 0; corner < polygonSize; corner++) {
            long at = base + corners[corner];
            x[corner] = MemoryUtil.memGetFloat(at + position);
            y[corner] = MemoryUtil.memGetFloat(at + position + 4);
            z[corner] = MemoryUtil.memGetFloat(at + position + 8);
            u[corner] = MemoryUtil.memGetFloat(at + uv);
            v[corner] = MemoryUtil.memGetFloat(at + uv + 4);
            midU += u[corner];
            midV += v[corner];
            if (motionDelta >= 0) putMove(at, corner, x[corner], y[corner], z[corner], u[corner], v[corner]);
        }
        if (midTexCoord >= 0) fillPerCorner(base, midU / polygonSize, midV / polygonSize, tangents);
    }

    /**
     * One tangent and one normal for every corner, read and written once. False, with nothing written, when the
     * quad has no area to take a face normal from.
     */
    private boolean fillQuad(long base, boolean renderingLevel, boolean tangents) {
        long a0 = base + corners[0];
        long a1 = base + corners[1];
        long a2 = base + corners[2];
        long a3 = base + corners[3];
        float u0 = MemoryUtil.memGetFloat(a0 + uv);
        float v0 = MemoryUtil.memGetFloat(a0 + uv + 4);
        float u1 = MemoryUtil.memGetFloat(a1 + uv);
        float v1 = MemoryUtil.memGetFloat(a1 + uv + 4);
        float u2 = MemoryUtil.memGetFloat(a2 + uv);
        float v2 = MemoryUtil.memGetFloat(a2 + uv + 4);
        float u3 = MemoryUtil.memGetFloat(a3 + uv);
        float v3 = MemoryUtil.memGetFloat(a3 + uv + 4);
        // summed from zero as the per-corner path sums, so corners at -0 give +0
        float midU = (0.0f + u0 + u1 + u2 + u3) / 4;
        float midV = (0.0f + v0 + v1 + v2 + v3) / 4;
        boolean replacesNormal = normal >= 0 && renderingLevel && levelFaceNormal;
        boolean faces = tangents || replacesNormal;
        int frame = ChimeraEntityVertexData.FLAT_TANGENT;
        int faceWord = 0;
        if (faces || motionDelta >= 0) {
            float x0 = MemoryUtil.memGetFloat(a0 + position);
            float y0 = MemoryUtil.memGetFloat(a0 + position + 4);
            float z0 = MemoryUtil.memGetFloat(a0 + position + 8);
            float x1 = MemoryUtil.memGetFloat(a1 + position);
            float y1 = MemoryUtil.memGetFloat(a1 + position + 4);
            float z1 = MemoryUtil.memGetFloat(a1 + position + 8);
            float x2 = MemoryUtil.memGetFloat(a2 + position);
            float y2 = MemoryUtil.memGetFloat(a2 + position + 4);
            float z2 = MemoryUtil.memGetFloat(a2 + position + 8);
            float x3 = MemoryUtil.memGetFloat(a3 + position);
            float y3 = MemoryUtil.memGetFloat(a3 + position + 4);
            float z3 = MemoryUtil.memGetFloat(a3 + position + 8);
            if (faces) {
                if (!ChimeraEntityVertexData.faceNormal(faceNormal, x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3)) {
                    return false;
                }
                float nx = faceNormal[0];
                float ny = faceNormal[1];
                float nz = faceNormal[2];
                if (tangents) {
                    frame = ChimeraEntityVertexData.tangent(nx, ny, nz, false,
                            x0, y0, z0, u0, v0, x1, y1, z1, u1, v1, x2, y2, z2, u2, v2);
                }
                if (replacesNormal) faceWord = ChimeraEntityVertexData.pack(nx, ny, nz, 0.0f);
            }
            if (motionDelta >= 0) {
                putMove(a0, 0, x0, y0, z0, u0, v0);
                putMove(a1, 1, x1, y1, z1, u1, v1);
                putMove(a2, 2, x2, y2, z2, u2, v2);
                putMove(a3, 3, x3, y3, z3, u3, v3);
            }
        }
        finishQuadCorner(a0, midU, midV, frame, tangents, faceWord, replacesNormal);
        finishQuadCorner(a1, midU, midV, frame, tangents, faceWord, replacesNormal);
        finishQuadCorner(a2, midU, midV, frame, tangents, faceWord, replacesNormal);
        finishQuadCorner(a3, midU, midV, frame, tangents, faceWord, replacesNormal);
        return true;
    }

    /** An unread tangent keeps the default its vertex started with. */
    private void finishQuadCorner(long at, float midU, float midV, int frame, boolean tangents, int faceWord,
                                  boolean replacesNormal) {
        MemoryUtil.memPutFloat(at + midTexCoord, midU);
        MemoryUtil.memPutFloat(at + midTexCoord + 4, midV);
        if (tangents) MemoryUtil.memPutInt(at + tangent, frame);
        if (replacesNormal) MemoryUtil.memPutInt(at + normal, faceWord);
    }

    /** For a triangle or a zero-area quad, each corner's tangent follows its own written normal. */
    private void fillPerCorner(long base, float midU, float midV, boolean tangents) {
        for (int corner = 0; corner < polygonSize; corner++) {
            long at = base + corners[corner];
            int frame = ChimeraEntityVertexData.FLAT_TANGENT;
            if (tangents && normal >= 0) {
                int word = MemoryUtil.memGetInt(at + normal);
                float nx = ChimeraEntityVertexData.unpack(word, 0);
                float ny = ChimeraEntityVertexData.unpack(word, 1);
                float nz = ChimeraEntityVertexData.unpack(word, 2);
                frame = cornerTangent(nx, ny, nz, true);
            }
            finishCorner(at, midU, midV, frame);
        }
    }

    private int cornerTangent(float nx, float ny, float nz, boolean flatten) {
        return ChimeraEntityVertexData.tangent(nx, ny, nz, flatten,
                x[0], y[0], z[0], u[0], v[0], x[1], y[1], z[1], u[1], v[1], x[2], y[2], z[2], u[2], v[2]);
    }

    private void putMove(long at, int corner, float x, float y, float z, float u, float v) {
        history.move(tracks[corner], ordinals[corner], x, y, z, u, v, moved);
        tracks[corner] = null;
        MemoryUtil.memPutShort(at + motionDelta, Float.floatToFloat16(moved[0]));
        MemoryUtil.memPutShort(at + motionDelta + 2, Float.floatToFloat16(moved[1]));
        MemoryUtil.memPutShort(at + motionDelta + 4, Float.floatToFloat16(moved[2]));
    }

    private void finishCorner(long at, float midU, float midV, int frame) {
        MemoryUtil.memPutFloat(at + midTexCoord, midU);
        MemoryUtil.memPutFloat(at + midTexCoord + 4, midV);
        MemoryUtil.memPutInt(at + tangent, frame);
    }

    private static int offset(VertexFormat format, String name) {
        VertexFormatElement element = element(format, name);
        return element == null ? -1 : format.getOffset(element);
    }

    private static int mask(VertexFormat format, String name) {
        VertexFormatElement element = element(format, name);
        return element == null ? 0 : element.mask();
    }

    private static VertexFormatElement element(VertexFormat format, String name) {
        int index = format.getElementAttributeNames().indexOf(name);
        return index < 0 ? null : format.getElements().get(index);
    }
}
