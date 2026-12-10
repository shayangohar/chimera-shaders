// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import org.joml.Matrix4f;

/**
 * The world camera this frame and last, for what follows it across frames. The projections map depth onto 0 to 1,
 * as the depth buffer holds it, and carry no jitter; the model views only turn, and {@code step} is how far the
 * camera moved since last frame, in blocks. {@code epoch} counts the restarts of the camera's history.
 */
public record CameraPair(Matrix4f projection, Matrix4f modelView, Matrix4f previousProjection,
        Matrix4f previousModelView, float stepX, float stepY, float stepZ, double x, double y, double z,
        float near, float far, int epoch) {}
