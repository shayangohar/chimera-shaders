// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.UniformRegistry;
import net.vulkanmod.vulkan.util.MappedBuffer;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** The camera values DLSS's motion pass reads by name, served for this frame and the last. */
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
