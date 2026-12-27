// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.render.PackLodInputs;
import org.joml.Matrix4f;

/**
 * Distant Horizons' uniforms, as Iris's DHCompat serves them: its planes, its distance in blocks and a projection of
 * its own for a pack that sees it. For any other, two fixed planes, the game's distance in chunks and the camera's
 * projections.
 */
final class LodUniforms {
    static final float ABSENT_PLANE = 0.01f;

    final Matrix4f projection = new Matrix4f();
    final Matrix4f projectionInverse = new Matrix4f();
    final Matrix4f previousProjection = new Matrix4f();
    private float nearPlane = ABSENT_PLANE;
    private float farPlane = ABSENT_PLANE;
    private int renderDistance;
    private boolean followed;

    float nearPlane() {
        return nearPlane;
    }

    float farPlane() {
        return farPlane;
    }

    int renderDistance() {
        return renderDistance;
    }

    void captureDistance(int renderDistanceChunks) {
        renderDistance = PackLodInputs.renderDistance(renderDistanceChunks);
    }

    /**
     * Follows the camera's projections to this frame; {@code lods} is null without Distant Horizons. The camera's is
     * upright for packs, whose bob is in gbufferModelView, so its angle and shape are all the LODs' takes, as in Iris.
     */
    void follow(PackLodInputs.Distances lods, Matrix4f camera, Matrix4f previousCamera) {
        if (lods == null) {
            nearPlane = ABSENT_PLANE;
            farPlane = ABSENT_PLANE;
            projection.set(camera);
            previousProjection.set(previousCamera);
        } else {
            nearPlane = lods.nearPlane();
            farPlane = PackLodInputs.farPlane(lods.renderDistance());
            previousProjection.set(projection);
            projection.setPerspective(camera.perspectiveFov(), camera.m11() / camera.m00(), nearPlane, farPlane);
            if (!followed) previousProjection.set(projection);
        }
        followed = lods != null;
        PackFrameState.invertOrIdentity(projection, projectionInverse);
    }

    void reset() {
        followed = false;
        projection.identity();
        projectionInverse.identity();
        previousProjection.identity();
    }
}
