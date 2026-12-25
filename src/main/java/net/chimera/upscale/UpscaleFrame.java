// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.upscale;

/**
 * One frame's inputs. The jitter is how far the content moved, in render pixels and the images' stored rows;
 * motion vectors point from a pixel to where it was last frame, scaled to render pixels. The sharpness, from 0 to
 * 1, is for an upscaler that sharpens itself.
 */
public record UpscaleFrame(Image color, Image depth, Image motion, Image output, float jitterX, float jitterY,
        float motionScaleX, float motionScaleY, boolean reset, float sharpness, View view) {
    /** A Vulkan image view the upscaler reads or, for the output, writes. */
    public record Image(long view, long image, int format, int width, int height, int aspect) {}

    /** The camera's planes in blocks and vertical field of view in radians, and the time since the last frame. */
    public record View(float near, float far, float fieldOfView, float millis) {}
}
