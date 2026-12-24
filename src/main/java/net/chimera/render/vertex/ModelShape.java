// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Vec3i;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

/**
 * A cube of a model's part or a face of an item, with what is the same in every frame worked out once: its corners,
 * and each face's texture, texture centre, normal and tangent. Posed, it is then written whole in the widened entity
 * layout, as FamilyVertexWriter fills in vertices written one at a time.
 */
public final class ModelShape {
    /** Off with -Dchimera.wholeShapes=false, to compare with a vertex at a time. */
    public static final boolean ON = !"false".equals(System.getProperty("chimera.wholeShapes"));
    /** Where the widened entity layout holds each input. */
    private static final int COLOUR = 12;
    private static final int UV = 16;
    private static final int OVERLAY = 24;
    private static final int NORMAL = 32;
    private static final int IDS = 36;
    private static final int CENTRE = 44;
    private static final int TANGENT = 52;
    private static final int MOVE = 56;
    private static final int FACE = 4;
    /** A baked quad's ints a vertex. */
    private static final int QUAD_INTS = 8;
    private static final float UNIT = 1e-3F;

    private final int vertices;
    /** Each corner once: x, y, z. */
    private final float[] corners;
    /** Each vertex's corner. */
    private final byte[] corner;
    /** Each vertex's texture coordinates, two floats. */
    private final long[] uv;
    /** Each face's. */
    private final long[] centre;
    private final float[] normal;
    /** Each face's: x, y, z and the handedness. */
    private final float[] tangent;

    /** A cube or face that keeps its shape. */
    public interface Holder {
        /** Null for one that has to be written a vertex at a time. */
        ModelShape chimera$shape();
    }

    /** A vertex builder that may take posed shapes whole. */
    public interface Sink {
        /**
         * Takes {@code shapes}, or returns false having written nothing.
         *
         * @param shapes each a {@link Holder}
         * @param colour ARGB
         * @param sprite where the shapes' texture lies on its atlas, or null for texture coordinates used as they are
         */
        boolean chimera$shapes(List<?> shapes, int colour, PoseStack.Pose pose, TextureAtlasSprite sprite, int light,
                               int overlay);
    }

    /** What the shapes of one draw share: their pose, their inputs, and where their moves come from. Kept for reuse. */
    public static final class Draw {
        private Matrix4f pose;
        private Matrix3f turn;
        /** -1 where the pose is mirrored, which turns a face's winding, and so its normal, the other way. */
        private float side;
        private TextureAtlasSprite sprite;
        private int colour;
        private long overlayAndLight;
        private long ids;
        private boolean tangents;
        private ObjectMotionHistory moves;
        private ObjectMotionHistory.Track track;
        private final float[] moved = new float[3];
        private final Vector3f point = new Vector3f();
        private float[] posed = new float[24];

        /** @param colour as the layout stores it */
        public void place(PoseStack.Pose pose, TextureAtlasSprite sprite, int colour, int overlay, int light) {
            this.pose = pose.pose();
            this.turn = pose.normal();
            this.side = this.pose.determinant3x3() < 0 ? -1 : 1;
            this.sprite = sprite;
            this.colour = colour;
            this.overlayAndLight = overlay & 0xFFFFFFFFL | (long) light << 32;
        }

        /**
         * @param ids   EntityIds, as FamilyVertexWriter writes them
         * @param moves null for a layout without them
         */
        public void own(long ids, boolean tangents, ObjectMotionHistory moves, Object owner) {
            this.ids = ids;
            this.tangents = tangents;
            this.moves = moves;
            this.track = moves == null ? null : moves.track(owner);
        }
    }

    private ModelShape(Recorder recorded) {
        vertices = recorded.count;
        corner = new byte[vertices];
        uv = new long[vertices];
        int faces = vertices / FACE;
        centre = new long[faces];
        normal = new float[faces * 3];
        tangent = new float[faces * 4];
        float[] found = new float[vertices * 3];
        int distinct = 0;
        for (int vertex = 0; vertex < vertices; vertex++) {
            int at = vertex * Recorder.FLOATS;
            int same = 0;
            while (same < distinct && !recorded.stands(at, found, same)) same++;
            if (same == distinct) System.arraycopy(recorded.values, at, found, distinct++ * 3, 3);
            corner[vertex] = (byte) same;
            uv[vertex] = pair(recorded.values[at + 3], recorded.values[at + 4]);
        }
        corners = Arrays.copyOf(found, distinct * 3);
        for (int face = 0; face < faces; face++) recorded.face(face, this);
    }

    /** What the game's own code draws for {@code cube}, unposed; null when a mod's cube is no set of a few quads. */
    public static ModelShape of(ModelPart.Cube cube) {
        Recorder recorder = new Recorder(6 * FACE);
        cube.compile(new PoseStack().last(), recorder, 0, 0, -1);
        return recorder.count % FACE == 0 && recorder.count <= Byte.MAX_VALUE ? new ModelShape(recorder) : null;
    }

    /** Null when the quad is tinted, which mods change as the game works it out, or its corners are not all white. */
    public static ModelShape of(BakedQuad quad) {
        int[] corners = quad.getVertices();
        if (quad.isTinted() || corners.length != FACE * QUAD_INTS) return null;
        Recorder recorder = new Recorder(FACE);
        Vec3i facing = quad.getDirection().getNormal();
        for (int at = 0; at < corners.length; at += QUAD_INTS) {
            if (corners[at + 3] != -1) return null;
            recorder.addVertex(Float.intBitsToFloat(corners[at]), Float.intBitsToFloat(corners[at + 1]),
                            Float.intBitsToFloat(corners[at + 2]))
                    .setUv(Float.intBitsToFloat(corners[at + 4]), Float.intBitsToFloat(corners[at + 5]))
                    .setNormal(facing.getX(), facing.getY(), facing.getZ());
        }
        return new ModelShape(recorder);
    }

    public int vertices() {
        return vertices;
    }

    /** For tests: how many floats its corners take. */
    int corners() {
        return corners.length;
    }

    /** Writes the shape, posed, from {@code to}, {@code stride} bytes a vertex. */
    public void write(long to, int stride, Draw draw) {
        if (draw.posed.length < corners.length) draw.posed = new float[corners.length];
        float[] posed = draw.posed;
        Vector3f point = draw.point;
        for (int i = 0; i < corners.length; i += 3) {
            // VulkanMod's own call, to the bit: a glint drawn over the model tests for its exact depth
            point.set(corners[i], corners[i + 1], corners[i + 2]).mulPosition(draw.pose);
            posed[i] = point.x;
            posed[i + 1] = point.y;
            posed[i + 2] = point.z;
        }
        int vertex = 0;
        for (int face = 0; face < centre.length; face++) {
            int normalWord = normal(face, draw.turn, draw.side);
            int tangentWord = draw.tangents ? tangent(face, draw.pose) : ChimeraEntityVertexData.FLAT_TANGENT;
            long centreWord = on(draw.sprite, centre[face]);
            for (int end = vertex + FACE; vertex < end; vertex++, to += stride) {
                int at = corner[vertex] * 3;
                long uvWord = on(draw.sprite, uv[vertex]);
                MemoryUtil.memPutFloat(to, posed[at]);
                MemoryUtil.memPutFloat(to + 4, posed[at + 1]);
                MemoryUtil.memPutFloat(to + 8, posed[at + 2]);
                MemoryUtil.memPutInt(to + COLOUR, draw.colour);
                MemoryUtil.memPutLong(to + UV, uvWord);
                MemoryUtil.memPutLong(to + OVERLAY, draw.overlayAndLight);
                MemoryUtil.memPutInt(to + NORMAL, normalWord);
                MemoryUtil.memPutLong(to + IDS, draw.ids);
                MemoryUtil.memPutLong(to + CENTRE, centreWord);
                MemoryUtil.memPutInt(to + TANGENT, tangentWord);
                if (draw.moves != null) move(to, draw, uvWord, at);
            }
        }
    }

    /** Texture coordinates of a whole texture, moved to where {@code sprite} has it on its atlas. */
    private static long on(TextureAtlasSprite sprite, long uv) {
        return sprite == null ? uv : pair(sprite.getU(first(uv)), sprite.getV(second(uv)));
    }

    private static void move(long to, Draw draw, long uv, int at) {
        float[] moved = draw.moved;
        draw.moves.move(draw.track, draw.track == null ? -1 : draw.track.nextOrdinal(), draw.posed[at],
                draw.posed[at + 1], draw.posed[at + 2], first(uv), second(uv), moved);
        MemoryUtil.memPutLong(to + MOVE, Float.floatToFloat16(moved[0]) & 0xFFFFL
                | (Float.floatToFloat16(moved[1]) & 0xFFFFL) << 16 | (Float.floatToFloat16(moved[2]) & 0xFFFFL) << 32);
    }

    private int normal(int face, Matrix3f turn, float side) {
        float x = normal[face * 3];
        float y = normal[face * 3 + 1];
        float z = normal[face * 3 + 2];
        return packed(turn.m00() * x + turn.m10() * y + turn.m20() * z,
                turn.m01() * x + turn.m11() * y + turn.m21() * z,
                turn.m02() * x + turn.m12() * y + turn.m22() * z, side, 0);
    }

    private int tangent(int face, Matrix4f pose) {
        float x = tangent[face * 4];
        float y = tangent[face * 4 + 1];
        float z = tangent[face * 4 + 2];
        return packed(pose.m00() * x + pose.m10() * y + pose.m20() * z,
                pose.m01() * x + pose.m11() * y + pose.m21() * z,
                pose.m02() * x + pose.m12() * y + pose.m22() * z, 1, tangent[face * 4 + 3]);
    }

    /** The direction as a unit one, times {@code side}. */
    private static int packed(float x, float y, float z, float side, float w) {
        float squared = x * x + y * y + z * z;
        float scale = Math.abs(squared - 1) < UNIT ? side : side / (float) Math.sqrt(squared);
        return ChimeraEntityVertexData.pack(x * scale, y * scale, z * scale, w);
    }

    private static long pair(float first, float second) {
        return Float.floatToRawIntBits(first) & 0xFFFFFFFFL | (long) Float.floatToRawIntBits(second) << 32;
    }

    private static float first(long pair) {
        return Float.intBitsToFloat((int) pair);
    }

    private static float second(long pair) {
        return Float.intBitsToFloat((int) (pair >>> 32));
    }

    /** Takes down a shape's vertices as the game draws them. */
    private static final class Recorder implements VertexConsumer {
        /** Position, texture and normal. */
        static final int FLOATS = 8;
        private float[] values;
        private int count;

        Recorder(int vertices) {
            values = new float[vertices * FLOATS];
        }

        /** Whether the vertex at {@code at} stands on corner {@code same} of {@code found}. */
        boolean stands(int at, float[] found, int same) {
            return values[at] == found[same * 3] && values[at + 1] == found[same * 3 + 1]
                    && values[at + 2] == found[same * 3 + 2];
        }

        /** Works out a face of {@code shape}, with the functions its vertices are filled in with one at a time. */
        void face(int face, ModelShape shape) {
            int a = face * FACE * FLOATS;
            int b = a + FLOATS;
            int c = b + FLOATS;
            int d = c + FLOATS;
            shape.centre[face] = pair((values[a + 3] + values[b + 3] + values[c + 3] + values[d + 3]) / FACE,
                    (values[a + 4] + values[b + 4] + values[c + 4] + values[d + 4]) / FACE);
            float[] normal = {values[a + 5], values[a + 6], values[a + 7]};
            ChimeraEntityVertexData.faceNormal(normal, values[a], values[a + 1], values[a + 2],
                    values[b], values[b + 1], values[b + 2], values[c], values[c + 1], values[c + 2],
                    values[d], values[d + 1], values[d + 2]);
            System.arraycopy(normal, 0, shape.normal, face * 3, 3);
            int tangent = ChimeraEntityVertexData.tangent(normal[0], normal[1], normal[2], false,
                    values[a], values[a + 1], values[a + 2], values[a + 3], values[a + 4],
                    values[b], values[b + 1], values[b + 2], values[b + 3], values[b + 4],
                    values[c], values[c + 1], values[c + 2], values[c + 3], values[c + 4]);
            for (int i = 0; i < 4; i++) shape.tangent[face * 4 + i] = ChimeraEntityVertexData.unpack(tangent, i);
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            int at = count++ * FLOATS;
            if (at == values.length) values = Arrays.copyOf(values, at * 2);
            values[at] = x;
            values[at + 1] = y;
            values[at + 2] = z;
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            values[count * FLOATS - 5] = u;
            values[count * FLOATS - 4] = v;
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            values[count * FLOATS - 3] = x;
            values[count * FLOATS - 2] = y;
            values[count * FLOATS - 1] = z;
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return this;
        }
    }
}
