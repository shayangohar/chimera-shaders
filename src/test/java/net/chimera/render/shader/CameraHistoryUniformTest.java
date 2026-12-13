// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.UniformRegistry;
import net.vulkanmod.vulkan.util.MappedBuffer;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** The camera values DLSS reads, served for this frame and the last, and the jitter it hands the world. */
final class CameraHistoryUniformTest {
    @Test
    void matricesServeThisFrameAndTheLast() {
        Matrix4f firstView = new Matrix4f().rotateY(0.3F);
        Matrix4f secondView = new Matrix4f().rotateX(-0.1F).rotateY(0.35F);
        Matrix4f firstProjection = new Matrix4f().perspective(1.2F, 16.0F / 9.0F, 0.05F, 512.0F);
        Matrix4f secondProjection = new Matrix4f().perspective(1.25F, 16.0F / 9.0F, 0.05F, 512.0F);
        PackFrameState state = new PackFrameState();
        state.rotateViewForTest(firstView, firstProjection);
        state.rotateViewForTest(secondView, secondProjection);
        assertServed(state, "gbufferModelViewInverse", new Matrix4f(secondView).invert());
        assertServed(state, "gbufferProjectionInverse", new Matrix4f(secondProjection).invert());
        assertServed(state, "gbufferPreviousModelView", firstView);
        assertServed(state, "gbufferPreviousProjection", firstProjection);
    }

    @Test
    void cameraPartsServeThisFrameAndTheLast() {
        PackFrameState state = new PackFrameState();
        state.advanceCameraForTest(1_000_000.75, 64.25, -12.5, false);
        state.advanceCameraForTest(1_000_001.25, 64.5, -13.0, false);
        assertInts(state, "cameraPositionInt", 1_000_001, 64, -13);
        assertFloats(state, "cameraPositionFract", 0.25F, 0.5F, 0.0F);
        assertInts(state, "previousCameraPositionInt", 1_000_000, 64, -13);
        assertFloats(state, "previousCameraPositionFract", 0.75F, 0.25F, 0.5F);
        assertEquals(Math.sqrt(0.5 * 0.5 + 0.25 * 0.25 + 0.5 * 0.5), state.cameraStep(), 1e-9);
    }

    /** DLSS restarts its history with the camera's: at the first frame and after a resize, not in between. */
    @Test
    void theHistoryEpochCountsRestarts() {
        Matrix4f view = new Matrix4f();
        Matrix4f projection = new Matrix4f().perspective(1.2F, 16.0F / 9.0F, 0.05F, 512.0F);
        PackFrameState state = new PackFrameState();
        state.updateViewport(1280, 720);
        state.rotateViewForTest(view, projection);
        int first = state.historyEpoch();
        state.rotateViewForTest(view, projection);
        assertEquals(first, state.historyEpoch(), "a steady frame keeps the history");
        state.updateViewport(1920, 1080);
        state.rotateViewForTest(view, projection);
        assertEquals(first + 1, state.historyEpoch(), "a resize restarts it");
    }

    /** Terrain's derived matrices follow the view each frame, stretched by nausea as it may be. */
    @Test
    void terrainsDerivedMatricesFollowTheView() {
        Matrix4f view = new Matrix4f().rotateY(0.7F).scale(1.0F, 1.3F, 0.8F).translate(4.0F, -2.0F, 9.0F);
        PackFrameState state = new PackFrameState();
        state.rotateViewForTest(view, new Matrix4f().perspective(1.2F, 16.0F / 9.0F, 0.05F, 512.0F));
        assertServed(state, UniformRegistry.NORMAL_MATRIX, new Matrix4f().set(new Matrix3f(view).invert().transpose()));
        assertServed(state, UniformRegistry.MODEL_VIEW_INVERSE, new Matrix4f(view).invert());
    }

    @Test
    void theJitterIsServed() {
        PackFrameState state = new PackFrameState();
        state.setClipJitter(0.001F, -0.002F);
        MappedBuffer served = served(state, UniformRegistry.CLIP_JITTER, "vec2", 8);
        assertEquals(0.001F, served.getFloat(0));
        assertEquals(-0.002F, served.getFloat(4));
    }

    /** Matrices are served column by column, as std140 lays them out. */
    private static void assertServed(PackFrameState state, String name, Matrix4f expected) {
        MappedBuffer served = served(state, name, "mat4", 64);
        float[] columns = expected.get(new float[16]);
        for (int index = 0; index < 16; index++) {
            assertEquals(columns[index], served.getFloat(index * 4), 1.0e-5F, name + " element " + index);
        }
    }

    private static void assertInts(PackFrameState state, String name, int... expected) {
        MappedBuffer served = served(state, name, "ivec3", 16);
        for (int axis = 0; axis < 3; axis++) assertEquals(expected[axis], served.getInt(axis * 4), name);
    }

    private static void assertFloats(PackFrameState state, String name, float... expected) {
        MappedBuffer served = served(state, name, "vec3", 16);
        for (int axis = 0; axis < 3; axis++) assertEquals(expected[axis], served.getFloat(axis * 4), 1.0e-6F, name);
    }

    private static MappedBuffer served(PackFrameState state, String name, String type, int bytes) {
        UniformRegistry.UniformDescriptor descriptor = UniformRegistry.descriptor(name, type);
        assertNotNull(descriptor, name + " is served");
        MappedBuffer buffer = new MappedBuffer(bytes);
        state.write(descriptor, type, buffer);
        return buffer;
    }
}
