// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import java.util.Arrays;
import java.util.function.Function;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** Depth images of made-up surfaces, as a camera that looks down a little sees them. */
final class Ground {
    static final int WIDTH = 640;
    static final int HEIGHT = 360;
    static final Matrix4f VIEW = new Matrix4f().rotateX(0.35F).rotateY(0.6F);
    static final Matrix4f GAME = LodFrameValues.gameClip(LodFrameValuesTest.converted(LodFrameValuesTest.game()),
            LodFrameValuesTest.converted(VIEW));
    static final Matrix4f LODS = LodFrameValues.clip(LodFrameValuesTest.converted(LodFrameValuesTest.game()),
            LodFrameValuesTest.planes(LodFrameValuesTest.game()), LodFrameValuesTest.converted(VIEW));

    private Ground() {
    }

    /** What the camera sees at each pixel: from where it is, or null for nothing. */
    static Vector3f[] seen(Function<Vector3f, Vector3f> surface) {
        Matrix4f back = GAME.invert(new Matrix4f());
        Vector3f[] seen = new Vector3f[WIDTH * HEIGHT];
        Arrays.parallelSetAll(seen, i -> {
            Vector4f ahead = back.transform(new Vector4f((i % WIDTH + 0.5F) / WIDTH * 2 - 1,
                    1 - (i / WIDTH + 0.5F) / HEIGHT * 2, 0.5F, 1));
            return surface.apply(new Vector3f(ahead.x, ahead.y, ahead.z).div(ahead.w).normalize());
        });
        return seen;
    }

    /** Where a ray from the camera meets the plane {@code height} blocks above it, if it does. */
    static Vector3f level(Vector3f ray, float height) {
        float blocks = height / ray.y;
        return blocks > 0 ? ray.mul(blocks, new Vector3f()) : null;
    }

    static float[] depths(Vector3f[] seen, Matrix4f clip, float nothing) {
        float[] depths = new float[seen.length];
        for (int i = 0; i < seen.length; i++) {
            if (seen[i] == null) {
                depths[i] = nothing;
            } else {
                Vector4f place = clip.transform(new Vector4f(seen[i], 1));
                depths[i] = place.z / place.w;
            }
        }
        return depths;
    }
}
