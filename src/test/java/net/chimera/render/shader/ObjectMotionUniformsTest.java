// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.ObjectMotionOutput;
import net.vulkanmod.vulkan.shader.Uniforms;
import net.vulkanmod.vulkan.util.MappedBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * The matrices a motion-writing program reads, as ObjectMotionOutput's shader uses them: a still point moves as
 * CameraMotion reprojects it, and a moving point by its own move too, from player space or terrain's clip. Points
 * are player space, the camera far from the origin.
 */
final class ObjectMotionUniformsTest {
    private static final int WIDTH = 1707;
    private static final int HEIGHT = 960;
    private static final double[] CAMERA = {1_000_000.75, 64.25, -12.5};
    private static final double[] PREVIOUS_CAMERA = {1_000_000.25, 64.0, -12.0};
    private static final Matrix4f VIEW = new Matrix4f().rotateX(-0.1F).rotateY(0.35F);
    private static final Matrix4f PREVIOUS_VIEW = new Matrix4f().rotateY(0.3F);
    private static final Matrix4f PROJECTION = new Matrix4f().perspective(1.2F, 16.0F / 9.0F, 0.05F, 512.0F);
    private static final Vector3f POINT = new Vector3f(1.5F, -0.25F, -6.0F);

    @BeforeAll
    static void register() {
        ObjectMotionUniforms.register();
    }

    @Test
    void aStillPointMovesAsCameraMotionReprojectsIt() {
        written();
        float[] expected = reprojected(POINT, new Vector3f());
        float[] moved = objectMotion(POINT, new Vector3f());
        assertEquals(expected[0], moved[0], 1e-3F, "x in render pixels");
        assertEquals(expected[1], moved[1], 1e-3F, "y in render pixels");
        assertNotEquals(0.0F, moved[0], "the camera turned and stepped");
    }

    /** The vertex's move is last frame's world position minus this frame's (ObjectMotionHistory). */
    @Test
    void aMovingPointAlsoMovesByItsOwnStep() {
        written();
        Vector3f move = new Vector3f(0.5F, 0.0F, -0.25F);
        float[] expected = reprojected(POINT, move);
        float[] moved = objectMotion(POINT, move);
        assertEquals(expected[0], moved[0], 1e-3F);
        assertEquals(expected[1], moved[1], 1e-3F);
    }

    /** Terrain starts from the host's raster clip; a still point moves as CameraMotion reprojects it. */
    @Test
    void aStillTerrainPointMovesAsCameraMotionReprojectsIt() {
        Vector4f clip = written().mvpForTest().transform(new Vector4f(POINT, 1.0F));
        float[] expected = reprojected(POINT, new Vector3f());
        float[] moved = terrainMotion(clip, clip);
        assertEquals(expected[0], moved[0], 1e-3F, "x in render pixels");
        assertEquals(expected[1], moved[1], 1e-3F, "y in render pixels");
    }

    /** The copy puts a swaying vertex where last frame's time had it, as this frame's camera sees it. */
    @Test
    void aSwayingTerrainPointAlsoMovesByThePacksStep() {
        Matrix4f mvp = written().mvpForTest();
        Vector3f sway = new Vector3f(0.125F, 0.0F, 0.0625F);
        float[] expected = reprojected(POINT, sway);
        float[] moved = terrainMotion(mvp.transform(new Vector4f(POINT, 1.0F)),
                mvp.transform(new Vector4f(new Vector3f(POINT).add(sway), 1.0F)));
        assertEquals(expected[0], moved[0], 1e-3F);
        assertEquals(expected[1], moved[1], 1e-3F);
    }

    @Test
    void theCopyReadsTheTimePacksReadLastFrame() {
        PackFrameState state = new PackFrameState();
        state.advanceFrameTime(0.25F);
        state.advanceFrameTime(0.125F);
        state.writeObjectMotionForTest(WIDTH, HEIGHT);
        assertEquals(0.25F, Uniforms.vec1f_uniformMap.get(ObjectMotionOutput.PREVIOUS_TIME).get());
    }

    private static PackFrameState written() {
        PackFrameState state = new PackFrameState();
        state.rotateViewForTest(PREVIOUS_VIEW, PROJECTION);
        state.rotateViewForTest(VIEW, PROJECTION);
        state.advanceCameraForTest(PREVIOUS_CAMERA[0], PREVIOUS_CAMERA[1], PREVIOUS_CAMERA[2], false);
        state.advanceCameraForTest(CAMERA[0], CAMERA[1], CAMERA[2], false);
        state.writeObjectMotionForTest(WIDTH, HEIGHT);
        return state;
    }

    /** The fragment's divides from a terrain vertex's clip now and its copy's at last frame's time. */
    private static float[] terrainMotion(Vector4f clip, Vector4f copied) {
        MappedBuffer scale = Uniforms.vec4f_uniformMap.get(ObjectMotionOutput.CLIP_SCALE).get();
        Vector4f current = new Vector4f(clip).mul(scale.getFloat(0), scale.getFloat(4), scale.getFloat(8),
                scale.getFloat(12));
        Vector4f previous = matrix(ObjectMotionOutput.PREVIOUS_CLIP_MOTION).transform(new Vector4f(copied));
        return new float[] {previous.x / previous.w - current.x / current.w,
                previous.y / previous.w - current.y / current.w};
    }

    /** The fragment's previous divide minus the current one, from the uploaded matrices. */
    private static float[] objectMotion(Vector3f point, Vector3f move) {
        Vector4f current = matrix(ObjectMotionOutput.CLIP).transform(new Vector4f(point, 1.0F));
        Vector4f previous = matrix(ObjectMotionOutput.PREVIOUS_CLIP).transform(
                new Vector4f(new Vector3f(point).add(move), 1.0F));
        return new float[] {previous.x / previous.w - current.x / current.w,
                previous.y / previous.w - current.y / current.w};
    }

    /** CameraMotion's formula: the point last frame, seen by last frame's camera, minus now, in render pixels. */
    private static float[] reprojected(Vector3f point, Vector3f move) {
        Vector3f lastFrame = new Vector3f(point).add(move).add((float) (CAMERA[0] - PREVIOUS_CAMERA[0]),
                (float) (CAMERA[1] - PREVIOUS_CAMERA[1]), (float) (CAMERA[2] - PREVIOUS_CAMERA[2]));
        Vector4f previous = new Matrix4f(PROJECTION).mul(PREVIOUS_VIEW).transform(new Vector4f(lastFrame, 1.0F));
        Vector4f current = new Matrix4f(PROJECTION).mul(VIEW).transform(new Vector4f(point, 1.0F));
        return new float[] {(previous.x / previous.w - current.x / current.w) * 0.5F * WIDTH,
                (previous.y / previous.w - current.y / current.w) * 0.5F * HEIGHT};
    }

    /** The column-major mat4 VulkanMod uploads for {@code name}. */
    private static Matrix4f matrix(String name) {
        MappedBuffer buffer = Uniforms.mat4f_uniformMap.get(name).get();
        float[] columns = new float[16];
        for (int component = 0; component < 16; component++) columns[component] = buffer.getFloat(component * 4);
        return new Matrix4f().set(columns);
    }
}
