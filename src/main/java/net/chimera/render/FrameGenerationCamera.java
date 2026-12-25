// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.framegen.Streamline;
import net.chimera.render.shader.CameraPair;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * The world camera as Streamline takes it. Streamline's matrices multiply row vectors and are stored by rows,
 * which is JOML's own storage of the matrices that multiply column vectors, so they pass as they are. Its clip
 * space has y up and the image's first row at the top, as the window's images have with GL's projection.
 */
final class FrameGenerationCamera {
    private FrameGenerationCamera() {}

    /**
     * The constants for a frame whose motion is {@code motionWidth} x {@code motionHeight} pixels in the window's
     * row order. The jitter is DLSS's, in render pixels and GL's rows, so its y turns over with the rows.
     */
    static Streamline.Constants constants(CameraPair camera, float jitterX, float jitterY, int motionWidth,
            int motionHeight, boolean reset) {
        Matrix4f viewToClip = camera.projection();
        Matrix4f clipToView = new Matrix4f(viewToClip).invert();
        Matrix4f viewToPlayer = new Matrix4f(camera.modelView()).invert();
        // back to the space around the camera, on by the camera's own move, then through last frame's camera
        Matrix4f clipToPrevious = new Matrix4f(camera.previousProjection()).mul(camera.previousModelView())
                .translate(camera.stepX(), camera.stepY(), camera.stepZ()).mul(viewToPlayer).mul(clipToView);
        Matrix4f previousToClip = new Matrix4f(clipToPrevious).invert();
        Vector3f right = viewToPlayer.transformDirection(new Vector3f(1, 0, 0)).normalize();
        Vector3f up = viewToPlayer.transformDirection(new Vector3f(0, 1, 0)).normalize();
        Vector3f forward = viewToPlayer.transformDirection(new Vector3f(0, 0, -1)).normalize();
        return new Streamline.Constants(viewToClip.get(new float[16]), clipToView.get(new float[16]),
                clipToPrevious.get(new float[16]), previousToClip.get(new float[16]), jitterX, -jitterY,
                1.0F / motionWidth, 1.0F / motionHeight,
                new float[] {(float) camera.x(), (float) camera.y(), (float) camera.z()},
                new float[] {up.x, up.y, up.z}, new float[] {right.x, right.y, right.z},
                new float[] {forward.x, forward.y, forward.z}, near(viewToClip), far(viewToClip),
                fieldOfView(viewToClip), viewToClip.m11() / viewToClip.m00(), reset);
    }

    /**
     * The near plane of a perspective projection with depth on 0 to 1. The planes come from the matrix that drew
     * the depth: the far plane a pack reads as a uniform is the render distance, a quarter of the projection's.
     */
    static float near(Matrix4f projection) {
        return projection.m32() / projection.m22();
    }

    /** The vertical field of view, in radians. */
    static float fieldOfView(Matrix4f projection) {
        return 2.0F * (float) Math.atan(1.0 / projection.m11());
    }

    /** The far plane; the largest float for a projection without one. */
    static float far(Matrix4f projection) {
        float far = projection.m32() / (projection.m22() + 1.0F);
        return Float.isFinite(far) && far > 0 ? far : Float.MAX_VALUE;
    }
}
