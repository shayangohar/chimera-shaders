// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.framegen.FrameGeneration;

/** How long the render thread waits for anything but itself: the GPU, the display and the player's Max Framerate. */
public final class FrameWaits {
    /** What handing a frame to the display may take of the CPU alone. */
    private static final long PRESENTING = 500_000;
    private static long limited;

    private FrameWaits() {
    }

    /** The game's own frame limiter slept for {@code nanos}. */
    public static void limited(long nanos) {
        limited += nanos;
    }

    /** All since the last call, with the {@code gpu} wait and the time in {@code present} that VulkanMod counted. */
    public static long take(long gpu, long present) {
        long waited = gpu + Math.max(0, present - PRESENTING) + limited + FrameGeneration.takeSleptNanos();
        limited = 0;
        return waited;
    }
}
