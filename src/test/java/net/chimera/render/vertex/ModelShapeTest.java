// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.vertex;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.EnumSet;
import java.util.List;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/** A shape written whole is the shape written a vertex at a time, but for the last bit of a packed direction. */
final class ModelShapeTest {
    private static final int OVERLAY = 10 << 16;
    private static final int LIGHT = 0x00F000A0;
    private static final ModelShape.Draw DRAW = new ModelShape.Draw();
    private static final EnumSet<Direction> ALL = EnumSet.allOf(Direction.class);
    private static final List<ModelPart.Cube> CUBES = List.of(
            cube(0, 0, 8, 8, 8, 0, false, ALL),
            cube(40, 16, 4, 12, 4, 0.25F, false, ALL),
            cube(40, 16, 3, 12, 4, 0, true, ALL),
            // a hanging sign's chain, and a decorated pot's side
            cube(0, 6, 3, 6, 0, 0, false, ALL),
            cube(1, 0, 14, 16, 0, 0, false, EnumSet.of(Direction.NORTH)));

    private static ModelPart.Cube cube(int u, int v, float width, float height, float depth, float grow,
                                       boolean mirrored, EnumSet<Direction> faces) {
        return new ModelPart.Cube(u, v, -4, -2, -1, width, height, depth, grow, grow, grow, mirrored, 64, 32, faces);
    }

    private static List<PoseStack> poses() {
        PoseStack plain = new PoseStack();
        PoseStack turned = new PoseStack();
        turned.translate(3.7F, -12.2F, 8.1F);
        turned.mulPose(new Quaternionf().rotationXYZ(0.3F, 1.1F, -2.2F));
        // as living entities are drawn, and a baby
        PoseStack living = new PoseStack();
        living.translate(1, 2, 3);
        living.mulPose(new Quaternionf().rotationXYZ(-0.8F, 0.2F, 0.1F));
        living.scale(-0.5F, -0.5F, 0.5F);
        // a slime squashed flat, and a pose turned inside out
        PoseStack squashed = new PoseStack();
        squashed.mulPose(new Quaternionf().rotationXYZ(0, 0.7F, 0));
        squashed.scale(1.4F, 0.6F, 1.4F);
        PoseStack mirrored = new PoseStack();
        mirrored.mulPose(new Quaternionf().rotationXYZ(0.4F, -0.7F, 0));
        mirrored.scale(1, 1, -1);
        return List.of(plain, turned, living, squashed, mirrored);
    }

    @Test
    void aWholeCubeMatchesItsVertices() {
        for (boolean tangents : new boolean[] {true, false}) {
            for (ModelPart.Cube cube : CUBES) {
                for (PoseStack pose : poses()) compare(cube, pose.last(), tangents, null, new Object());
            }
        }
    }

    @Test
    void aWholeCubeMovesAsItsVerticesDo() {
        ObjectMotionHistory slow = new ObjectMotionHistory();
        ObjectMotionHistory whole = new ObjectMotionHistory();
        Object mob = new Object();
        PoseStack pose = new PoseStack();
        for (int frame = 0; frame < 3; frame++) {
            slow.beginFrame(new Vec3(frame, 0, 0));
            whole.beginFrame(new Vec3(frame, 0, 0));
            pose.translate(0.3F, 0, 0.1F);
            pose.mulPose(new Quaternionf().rotationY(0.2F));
            for (ModelPart.Cube cube : CUBES.subList(0, 2)) {
                compare(cube, pose.last(), true, new ObjectMotionHistory[] {slow, whole}, mob);
            }
        }
    }

    private static void compare(ModelPart.Cube cube, PoseStack.Pose pose, boolean tangents,
                                ObjectMotionHistory[] moves, Object owner) {
        VertexFormat format = ChimeraVertexFormats.family(ChimeraVertexFormats.EXTENDED_ENTITY, moves != null);
        int stride = format.getVertexSize();
        ModelShape shape = ModelShape.of(cube);
        long whole = MemoryUtil.nmemCalloc(shape.vertices(), stride);
        try (FamilyBuilderHarness slow = moves == null
                ? new FamilyBuilderHarness(format, VertexFormat.Mode.QUADS, 4096, true)
                : new FamilyBuilderHarness(format, VertexFormat.Mode.QUADS, moves[0])) {
            slow.ids(17, 3, 9);
            slow.owner = owner;
            slow.renderingLevel = true;
            slow.tangents = tangents;
            int written = write(cube, pose, slow);
            slow.build();
            DRAW.place(pose, null, 0xFF332211, OVERLAY, LIGHT);
            DRAW.own(FamilyVertexWriter.ids(17, 3, 9), tangents, moves == null ? null : moves[1], owner);
            shape.write(whole, stride, DRAW);

            assertEquals(written, shape.vertices());
            for (int vertex = 0; vertex < written; vertex++) {
                long at = whole + (long) vertex * stride;
                boolean flat = flat(slow, vertex);
                for (int offset = 0; offset < stride; offset += 4) {
                    boolean direction = offset == 32 || offset == 52;
                    // a face with no area shows nowhere, whichever way it points
                    if (direction && flat) continue;
                    int expected = slow.word(vertex, offset);
                    int actual = MemoryUtil.memGetInt(at + offset);
                    if (!direction) {
                        assertEquals(expected, actual, "vertex " + vertex + " offset " + offset);
                        continue;
                    }
                    for (int shift = 0; shift < 32; shift += 8) {
                        int apart = (byte) (expected >> shift) - (byte) (actual >> shift);
                        assertTrue(Math.abs(apart) <= 1, "vertex " + vertex + " offset " + offset + ": "
                                + Integer.toHexString(expected) + " and " + Integer.toHexString(actual));
                    }
                }
            }
        } finally {
            MemoryUtil.nmemFree(whole);
        }
    }

    /** Whether the vertex's face has no area. */
    private static boolean flat(FamilyBuilderHarness slow, int vertex) {
        Vector3f[] corners = new Vector3f[4];
        for (int i = 0; i < 4; i++) {
            int at = vertex / 4 * 4 + i;
            corners[i] = new Vector3f(slow.floatAt(at, 0), slow.floatAt(at, 4), slow.floatAt(at, 8));
        }
        return corners[2].sub(corners[0]).cross(corners[3].sub(corners[1])).lengthSquared() < 1e-9F;
    }

    /** The cube a vertex at a time, posed as VulkanMod poses it; how many it has. */
    private static int write(ModelPart.Cube cube, PoseStack.Pose pose, FamilyBuilderHarness slow) {
        int[] count = {0};
        cube.compile(new PoseStack().last(), new VertexConsumer() {
            private final Vector3f at = new Vector3f();
            private float u;
            private float v;

            @Override
            public VertexConsumer addVertex(float x, float y, float z) {
                at.set(x, y, z).mulPosition(pose.pose());
                return this;
            }

            @Override
            public VertexConsumer setUv(float newU, float newV) {
                u = newU;
                v = newV;
                return this;
            }

            @Override
            public VertexConsumer setNormal(float x, float y, float z) {
                Vector3f normal = new Vector3f(x, y, z).mul(pose.normal()).normalize();
                slow.vertex(at.x, at.y, at.z).setColor(0x11, 0x22, 0x33, 0xFF).setUv(u, v).setOverlay(OVERLAY)
                        .setLight(LIGHT).setNormal(normal.x, normal.y, normal.z);
                count[0]++;
                return this;
            }

            @Override
            public VertexConsumer setColor(int red, int green, int blue, int alpha) {
                return this;
            }

            @Override
            public VertexConsumer setUv1(int newU, int newV) {
                return this;
            }

            @Override
            public VertexConsumer setUv2(int newU, int newV) {
                return this;
            }
        }, 0, 0, -1);
        return count[0];
    }

    @Test
    void anItemsFaceIsAShapeUnlessItIsColoured() {
        int[] corners = new int[4 * 8];
        for (int i = 0; i < 4; i++) {
            corners[i * 8] = Float.floatToRawIntBits(i == 1 || i == 2 ? 1 : 0);
            corners[i * 8 + 1] = Float.floatToRawIntBits(i > 1 ? 1 : 0);
            corners[i * 8 + 3] = -1;
            corners[i * 8 + 4] = Float.floatToRawIntBits(i / 8F);
        }
        ModelShape face = ModelShape.of(new BakedQuad(corners, -1, Direction.SOUTH, null, true));
        assertEquals(4, face.vertices());
        long at = MemoryUtil.nmemCalloc(4, 56);
        try {
            DRAW.place(new PoseStack().last(), null, 0xFF332211, OVERLAY, LIGHT);
            DRAW.own(0, true, null, null);
            face.write(at, 56, DRAW);
            for (int i = 0; i < 4; i++) {
                assertEquals(i == 1 || i == 2 ? 1 : 0, MemoryUtil.memGetFloat(at + i * 56L));
                assertEquals(i / 8F, MemoryUtil.memGetFloat(at + i * 56L + 16));
                assertEquals(0xFF332211, MemoryUtil.memGetInt(at + i * 56L + 12));
                assertEquals(ChimeraEntityVertexData.pack(0, 0, 1, 0), MemoryUtil.memGetInt(at + i * 56L + 32));
            }
        } finally {
            MemoryUtil.nmemFree(at);
        }
        assertNull(ModelShape.of(new BakedQuad(corners, 0, Direction.SOUTH, null, true)), "tinted");
        corners[3] = 0xFF00FF00;
        assertNull(ModelShape.of(new BakedQuad(corners, -1, Direction.SOUTH, null, true)));
    }

    @Test
    void anEqualCornerIsPosedOnce() {
        ModelShape chain = ModelShape.of(CUBES.get(3));
        assertEquals(24, chain.vertices());
        assertArrayEquals(new int[] {24, 12, 12}, new int[] {ModelShape.of(CUBES.get(0)).corners(), chain.corners(),
                ModelShape.of(CUBES.get(4)).corners()}, "eight corners, and four of a flat box");
    }
}
