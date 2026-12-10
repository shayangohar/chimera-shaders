// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import org.joml.Matrix4f;

/**
 * The world camera this frame and last. The projections map depth onto 0 to 1, without jitter; the model views
 * only turn; {@code step} is the camera's move since last frame, in blocks; {@code epoch} counts history restarts.
 */
public record CameraPair(Matrix4f projection, Matrix4f modelView, Matrix4f previousProjection,
        Matrix4f previousModelView, float stepX, float stepY, float stepZ, double x, double y, double z,
        int epoch) {}
