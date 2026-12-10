// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.framegen.Streamline;
import net.chimera.render.shader.CameraPair;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameGenerationCameraTest {
    private static final float FOV = (float) Math.toRadians(70);
    private static final float ASPECT = 16.0F / 9.0F;

    /** GL's projection with depth on 0 to 1, as the frame state's raster projection. */
    private static Matrix4f projection() {
        return new Matrix4f().perspective(FOV, ASPECT, 0.05F, 256.0F, true);
    }

    private static CameraPair camera(Matrix4f modelView, Matrix4f previousModelView, float stepX, float stepY,
            float stepZ) {
        return new CameraPair(projection(), modelView, projection(), previousModelView, stepX, stepY, stepZ, 8, 64,
                8, 1);
    }

    /** A matrix as Streamline reads it: stored by rows, multiplying a row vector on its left. */
    private static Vector4f throughRows(float[] rows, Vector4f vector) {
        float[] in = {vector.x, vector.y, vector.z, vector.w};
        float[] out = new float[4];
        for (int column = 0; column < 4; column++) {
            for (int row = 0; row < 4; row++) out[column] += in[row] * rows[row * 4 + column];
        }
        return new Vector4f(out[0], out[1], out[2], out[3]);
    }

    @Test
    void aStillPointLandsWhereLastFramesCameraSawIt() {
        Matrix4f modelView = new Matrix4f().rotateY(0.3F).rotateX(-0.1F);
        Matrix4f previous = new Matrix4f().rotateY(0.1F);
        // the camera moved two blocks east and half a block up since last frame
        Streamline.Constants constants = FrameGenerationCamera.constants(camera(modelView, previous, 2, 0.5F, 0),
                0, 0, 640, 360, false);
        // a point around this frame's camera, which last frame's camera saw further off by the camera's move
        Vector4f point = new Vector4f(1.5F, -0.75F, -12, 1);
        Vector4f clip = new Matrix4f(projection()).mul(modelView).transform(new Vector4f(point));
        Vector4f before = new Matrix4f(projection()).mul(previous)
                .transform(new Vector4f(point.x + 2, point.y + 0.5F, point.z, 1));
        Vector4f mapped = throughRows(constants.clipToPreviousClip(), clip);
        assertEquals(before.x / before.w, mapped.x / mapped.w, 1e-4F);
        assertEquals(before.y / before.w, mapped.y / mapped.w, 1e-4F);
        assertEquals(before.z / before.w, mapped.z / mapped.w, 1e-4F);
        Vector4f back = throughRows(constants.previousClipToClip(), mapped);
        assertEquals(clip.x / clip.w, back.x / back.w, 1e-4F);
        assertEquals(clip.y / clip.w, back.y / back.w, 1e-4F);
    }

    @Test
    void theProjectionGoesToStreamlineByRowsWithYUp() {
        Streamline.Constants constants = FrameGenerationCamera.constants(
                camera(new Matrix4f(), new Matrix4f(), 0, 0, 0), 0, 0, 640, 360, false);
        Vector4f clip = throughRows(constants.viewToClip(), new Vector4f(0, 1, -10, 1));
        assertTrue(clip.y > 0, "a point above the camera stays above: the window's first row is the top");
        assertEquals(10, clip.w, 1e-5F, "w is the distance ahead");
        float depth = clip.z / clip.w;
        assertTrue(depth > 0 && depth < 1, "depth as the depth buffer holds it: " + depth);
        Vector4f view = throughRows(constants.clipToView(), clip);
        assertEquals(-10, view.z / view.w, 1e-3F);
        assertEquals(FOV, constants.fov(), 1e-5F);
        assertEquals(ASPECT, constants.aspect(), 1e-5F);
        assertEquals(0.05F, constants.near(), 1e-6F, "the planes that drew the depth");
        assertEquals(256.0F, constants.far(), 0.5F, "as near as floats hold it beside so close a near plane");
        assertFalse(constants.depthInverted());
    }

    @Test
    void aProjectionWithoutAFarPlaneHasTheLargestOne() {
        Matrix4f endless = new Matrix4f().perspective(FOV, ASPECT, 0.05F, Float.POSITIVE_INFINITY, true);
        assertEquals(0.05F, FrameGenerationCamera.near(endless), 1e-6F);
        assertEquals(Float.MAX_VALUE, FrameGenerationCamera.far(endless));
    }

    @Test
    void theCamerasAxesAreTheWorlds() {
        // Minecraft's model view turns the world against the camera: a quarter turn looks down -x
        Streamline.Constants constants = FrameGenerationCamera.constants(
                camera(new Matrix4f().rotateY((float) Math.toRadians(-90)), new Matrix4f(), 0, 0, 0), 0, 0, 640,
                360, true);
        assertEquals(-1, constants.forward()[0], 1e-5F);
        assertEquals(0, constants.forward()[2], 1e-5F);
        assertEquals(1, constants.up()[1], 1e-5F);
        assertEquals(-1, constants.right()[2], 1e-5F);
        assertTrue(constants.reset());
        assertEquals(8, constants.position()[0]);
        assertEquals(64, constants.position()[1]);
    }

    @Test
    void jitterAndMotionAreInTheWindowsRows() {
        Streamline.Constants constants = FrameGenerationCamera.constants(
                camera(new Matrix4f(), new Matrix4f(), 0, 0, 0), 0.25F, -0.375F, 640, 360, false);
        assertEquals(0.25F, constants.jitterX());
        assertEquals(0.375F, constants.jitterY(), "GL's rows run the other way");
        assertEquals(1.0F / 640, constants.motionScaleX());
        assertEquals(1.0F / 360, constants.motionScaleY());
        assertFalse(constants.motionJittered());
    }
}
