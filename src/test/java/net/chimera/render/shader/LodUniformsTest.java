// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.render.PackLodInputs;
import net.chimera.shaderpack.PackEngineDefines;
import net.chimera.shaderpack.UniformRegistry;
import net.vulkanmod.vulkan.util.MappedBuffer;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a pack's Distant Horizons uniforms hold, as Iris's DHCompat works them out. */
final class LodUniformsTest {
    private static final float FAR = (128 * 16 + 512) * (float) Math.sqrt(2.0);

    @AfterEach
    void drawNone() {
        PackLodInputs.leave();
        PackEngineDefines.setDistantHorizons(false);
    }

    /** Distant Horizons 128 chunks far, with this near plane. */
    private static void follow(float near) {
        PackLodInputs.follow(new PackLodInputs.Distances() {
            @Override
            public float nearPlane() {
                return near;
            }

            @Override
            public int renderDistance() {
                return 128 * 16;
            }
        });
    }

    private static Matrix4f camera(float fov) {
        return new Matrix4f().setPerspective((float) Math.toRadians(fov), 16.0F / 9.0F, 0.05F, 768.0F);
    }

    private static float value(PackFrameState state, String name) {
        MappedBuffer buffer = new MappedBuffer(4);
        state.write(UniformRegistry.descriptor(name, "float"), "float", buffer);
        return buffer.getFloat(0);
    }

    private static Matrix4f matrix(PackFrameState state, String name) {
        MappedBuffer buffer = new MappedBuffer(64);
        state.write(UniformRegistry.descriptor(name, "mat4"), "mat4", buffer);
        float[] values = new float[16];
        for (int i = 0; i < 16; i++) values[i] = buffer.getFloat(i * 4);
        return new Matrix4f().set(values);
    }

    private static void assertMatrix(Matrix4f expected, PackFrameState state, String name) {
        Matrix4f actual = matrix(state, name);
        for (int i = 0; i < 16; i++) {
            float value = expected.get(i / 4, i % 4);
            assertEquals(value, actual.get(i / 4, i % 4), Math.abs(value) * 1e-4F + 1e-6F, name + " " + i);
        }
    }

    @Test
    void lodsProjectWithTheCamerasViewAndTheirOwnPlanes() {
        PackEngineDefines.setDistantHorizons(true);
        PackFrameState state = new PackFrameState();
        follow(2.5F);
        state.rotateViewForTest(new Matrix4f(), camera(70));
        Matrix4f first = new Matrix4f().setPerspective((float) Math.toRadians(70), 16.0F / 9.0F, 2.5F, FAR);
        assertMatrix(first, state, "dhProjection");
        assertMatrix(new Matrix4f(first).invert(), state, "dhProjectionInverse");
        assertMatrix(first, state, "dhPreviousProjection");
        assertMatrix(camera(70), state, "gbufferProjection");
        assertEquals(2.5F, value(state, "dhNearPlane"));
        assertEquals(FAR, value(state, "dhFarPlane"));

        follow(4.0F);
        state.rotateViewForTest(new Matrix4f(), camera(60));
        assertMatrix(new Matrix4f().setPerspective((float) Math.toRadians(60), 16.0F / 9.0F, 4.0F, FAR), state,
                "dhProjection");
        assertMatrix(first, state, "dhPreviousProjection");
    }

    /** A pack's bob is in its model view (ChimeraModelViewBobbingMixin), so no step clips a far LOD. */
    @Test
    void aBobbingViewKeepsEveryLod() {
        PackEngineDefines.setDistantHorizons(true);
        follow(2.5F);
        Matrix4f turn = new Matrix4f().rotateX(0.3F).rotateY(1.2F);
        Matrix4f bob = new Matrix4f().translate(0.02F, -0.05F, 0).rotateZ((float) Math.toRadians(0.2))
                .rotateX((float) Math.toRadians(0.5));
        PackFrameState state = new PackFrameState();
        state.rotateViewForTest(new Matrix4f(bob).mul(turn), camera(70));
        assertLodsKept(state);
        Matrix4f drawn = matrix(state, "dhProjection").mul(matrix(state, "gbufferModelView"));
        state.rotateViewForTest(turn, camera(70));
        Matrix4f remembered = matrix(state, "dhPreviousProjection").mul(matrix(state, "gbufferPreviousModelView"));
        assertTrue(drawn.equals(remembered, 1e-4F), "last frame's, with its bob");
    }

    /** Every place in view is inside the depth range and is found again from the depth it leaves. */
    private static void assertLodsKept(PackFrameState state) {
        Matrix4f clip = matrix(state, "dhProjection").mul(matrix(state, "gbufferModelView"));
        Matrix4f projectionInverse = matrix(state, "dhProjectionInverse");
        Matrix4f modelViewInverse = matrix(state, "gbufferModelViewInverse");
        for (int at = 0; at < 19 * 19; at++) {
            for (float away = 20; away < FAR; away *= 1.5F) {
                Vector4f place = new Vector4f((at % 19 - 9) / 10F * away * 1.2F, (at / 19 - 9) / 10F * away * 0.68F,
                        -away, 1).mul(modelViewInverse);
                Vector4f drawn = clip.transform(place, new Vector4f());
                // what the converted stage and the depth buffer make of it, and what a pack reads back
                float depth = 0.5F * (drawn.z + drawn.w) / drawn.w;
                assertTrue(depth > 0 && depth < 1, depth + " at " + place);
                Vector4f found = new Vector4f(drawn.x / drawn.w, drawn.y / drawn.w, depth * 2 - 1, 1)
                        .mul(projectionInverse);
                found.div(found.w).mul(modelViewInverse);
                assertEquals(0, found.distance(place), 0.005F * away, "from " + depth + " at " + place);
            }
        }
    }

    /** What an engine hands over reaches no pack that was loaded without Distant Horizons. */
    @Test
    void aPackThatDoesNotSeeDistantHorizonsKeepsIrissStandIns() {
        follow(2.5F);
        PackFrameState state = new PackFrameState();
        state.rotateViewForTest(new Matrix4f(), camera(70));
        assertMatrix(camera(70), state, "dhProjection");
        assertEquals(0.01F, value(state, "dhNearPlane"));
        assertEquals(0.01F, value(state, "dhFarPlane"));
        assertEquals(12, PackLodInputs.renderDistance(12), "in chunks");
        PackEngineDefines.setDistantHorizons(true);
        assertEquals(2048, PackLodInputs.renderDistance(12), "in blocks");
    }

    /** Iris asks Distant Horizons on every frame, whether it drew any LODs or not. */
    @Test
    void theDistancesHoldUntilThePackHasLoadedAgain() {
        PackEngineDefines.setDistantHorizons(true);
        follow(2.5F);
        PackLodInputs.leave();
        PackFrameState state = new PackFrameState();
        state.rotateViewForTest(new Matrix4f(), camera(70));
        assertEquals(2.5F, value(state, "dhNearPlane"));
        assertEquals(FAR, value(state, "dhFarPlane"));
        assertEquals(2048, PackLodInputs.renderDistance(12));
    }
}
