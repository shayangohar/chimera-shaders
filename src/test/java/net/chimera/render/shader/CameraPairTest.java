// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The camera pair the frame state hands a consumer that follows the camera across frames. */
final class CameraPairTest {
    /** GL's projection, as Minecraft hands it over; the far plane is four times the render distance. */
    private static Matrix4f projection(float fov) {
        return new Matrix4f().perspective(fov, 16.0F / 9.0F, 0.05F, 512.0F);
    }

    @Test
    void bothCamerasDrawDepthAsTheDepthBufferHoldsIt() {
        PackFrameState state = new PackFrameState();
        state.rotateViewForTest(new Matrix4f().rotateY(0.3F), projection(1.2F));
        state.rotateViewForTest(new Matrix4f().rotateY(0.35F), projection(1.25F));
        CameraPair pair = state.cameraPair();
        Vector4f point = new Vector4f(1, -2, -30, 1);
        for (int which = 0; which < 2; which++) {
            Matrix4f raster = which == 0 ? pair.projection() : pair.previousProjection();
            Vector4f legacy = projection(which == 0 ? 1.25F : 1.2F).transform(new Vector4f(point));
            Vector4f clip = raster.transform(new Vector4f(point));
            assertEquals(legacy.x / legacy.w, clip.x / clip.w, 1e-6F, "x as GL's");
            assertEquals(legacy.y / legacy.w, clip.y / clip.w, 1e-6F, "y as GL's, up");
            assertEquals(legacy.z / legacy.w * 0.5F + 0.5F, clip.z / clip.w, 1e-6F, "depth on 0 to 1");
        }
        assertEquals(0.35F, (float) Math.atan2(pair.modelView().m20(), pair.modelView().m00()), 1e-6F);
        assertEquals(0.3F, (float) Math.atan2(pair.previousModelView().m20(), pair.previousModelView().m00()),
                1e-6F, "last frame's view");
    }

    @Test
    void theStepIsHowFarTheCameraCame() {
        PackFrameState state = new PackFrameState();
        state.advanceCameraForTest(1_000_000.75, 64.25, -12.5, false);
        state.advanceCameraForTest(1_000_001.25, 64.5, -13.0, false);
        CameraPair pair = state.cameraPair();
        assertEquals(0.5F, pair.stepX(), "this frame's place less last frame's, exact far from the origin");
        assertEquals(0.25F, pair.stepY());
        assertEquals(-0.5F, pair.stepZ());
        assertEquals(1_000_001.25, pair.x());
    }

    /** What CameraMotion's kernel computes for a still point is what the pair's matrices give a consumer. */
    @Test
    void theStepMovesAStillPointAsTheMotionPassDoes() {
        PackFrameState state = new PackFrameState();
        Matrix4f first = new Matrix4f().rotateY(0.3F);
        Matrix4f second = new Matrix4f().rotateY(0.34F).rotateX(0.02F);
        state.rotateViewForTest(first, projection(1.2F));
        state.advanceCameraForTest(10, 64, 10, false);
        state.rotateViewForTest(second, projection(1.2F));
        state.advanceCameraForTest(10.4, 64.1, 9.8, false);
        CameraPair pair = state.cameraPair();
        // the kernel: back from this frame's clip to the space around the camera, on by the camera's move,
        // through last frame's view and projection
        Vector4f ndc = new Vector4f(0.3F, -0.2F, 0.4F, 1);
        Vector4f view = new Matrix4f(projection(1.2F)).invert().transform(new Vector4f(ndc));
        view.div(view.w);
        Vector4f player = new Matrix4f(second).invert().transform(new Vector4f(view));
        player.add(0.4F, 0.1F, -0.2F, 0);
        Vector4f kernel = projection(1.2F).transform(new Matrix4f(first).transform(new Vector4f(player)));
        // a consumer: the same point in the raster clip space, through the pair
        Vector4f clip = new Vector4f(ndc.x, ndc.y, ndc.z * 0.5F + 0.5F, 1);
        Vector4f consumer = new Matrix4f(pair.previousProjection()).mul(pair.previousModelView())
                .translate(pair.stepX(), pair.stepY(), pair.stepZ()).mul(new Matrix4f(pair.modelView()).invert())
                .mul(new Matrix4f(pair.projection()).invert()).transform(new Vector4f(clip));
        assertEquals(kernel.x / kernel.w, consumer.x / consumer.w, 1e-4F);
        assertEquals(kernel.y / kernel.w, consumer.y / consumer.w, 1e-4F);
    }
}
