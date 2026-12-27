// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import com.seibel.distanthorizons.core.util.RenderUtil;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The LODs' projection next to the one Distant Horizons makes for its own engine. */
final class LodFrameValuesTest {
    private static final float NEAR = 7.5F;
    private static final float FAR = 9000;

    /** Row by row, as Distant Horizons keeps them. */
    private static DhApiMat4f converted(Matrix4f matrix) {
        return new DhApiMat4f(matrix.transpose(new Matrix4f()).get(new float[16]));
    }

    private static Matrix4f converted(DhApiMat4f matrix) {
        return new Matrix4f().set(matrix.getValuesAsArray()).transpose();
    }

    /** The game's own, whose far plane VulkanMod puts at infinity. */
    private static Matrix4f game() {
        return new Matrix4f().perspective((float) Math.toRadians(70), 16 / 9F, 0.05F, Float.POSITIVE_INFINITY);
    }

    /** What Distant Horizons does to the game's projection. */
    private static DhApiMat4f planes(Matrix4f projection) {
        DhApiMat4f planes = converted(projection);
        RenderUtil.setClipPlanes(planes, FAR, NEAR, true);
        return planes;
    }

    @Test
    void aStillViewIsProjectedAsDistantHorizonsDoes() {
        Matrix4f view = new Matrix4f().rotateX(0.3F).rotateY(1.2F);
        Matrix4f clip = LodFrameValues.clip(converted(game()), planes(game()), converted(view));
        Matrix4f theirs = converted(planes(game())).mul(view);
        for (int i = 0; i < 16; i++) {
            assertEquals(theirs.get(i / 4, i % 4), clip.get(i / 4, i % 4), 1e-4F, "column " + i / 4 + ", row " + i % 4);
        }
    }

    /** Halfway through a step the game tilts the projection by up to half a degree. */
    @Test
    void aBobbingViewKeepsItsDepth() {
        Matrix4f bobbing = game().translate(0.02F, -0.05F, 0).rotateZ((float) Math.toRadians(0.2))
                .rotateX((float) Math.toRadians(0.5));
        DhApiMat4f still = converted(new Matrix4f());
        Matrix4f clip = LodFrameValues.clip(converted(bobbing), planes(bobbing), still);
        Matrix4f theirs = converted(planes(bobbing));
        int lost = 0;
        for (int row = -9; row <= 9; row++) {
            for (int column = -9; column <= 9; column++) {
                float last = 1;
                for (float away = 20; away < 8000; away *= 1.5F) {
                    Vector4f point = new Vector4f(column / 10F * away * 1.2F, row / 10F * away * 0.68F, -away, 1);
                    Vector4f place = clip.transform(point, new Vector4f());
                    float depth = place.z / place.w;
                    assertTrue(depth > 0 && depth < last, depth + " after " + last + " at " + point);
                    // from the tilted eye, so not exactly the distance ahead
                    assertEquals(NEAR / away, depth, 0.02F * NEAR / away + NEAR / FAR);
                    last = depth;
                    if (theirs.transform(point, new Vector4f()).z < 0) lost++;
                }
            }
        }
        // the reason for not using the projection Distant Horizons hands over
        assertTrue(lost > 500, lost + " points lost with Distant Horizons' own");
    }
}
