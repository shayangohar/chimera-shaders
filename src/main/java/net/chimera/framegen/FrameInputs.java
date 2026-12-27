// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

/**
 * One world frame's camera and images for frame generation, in the window's row order, each image left as it is
 * until the frame is shown: the world's depth and motion, the frame before the interface, and the milliseconds since
 * the last one.
 */
public record FrameInputs(Camera camera, Image depth, Image motion, Image colour, float millis) {
    /** A Vulkan image a generator reads, in {@code layout} when it does. */
    public record Image(long image, long view, int layout, int format, int width, int height, int usage) {}

    /**
     * The camera for one frame. Matrices are row-major, sixteen floats, and carry no jitter; the motion scale
     * turns the stored motion into fractions of the screen.
     */
    public record Camera(float[] viewToClip, float[] clipToView, float[] clipToPreviousClip,
            float[] previousClipToClip, float jitterX, float jitterY, float motionScaleX, float motionScaleY,
            float[] position, float[] up, float[] right, float[] forward, float near, float far, float fov,
            float aspect, boolean reset) {}
}
