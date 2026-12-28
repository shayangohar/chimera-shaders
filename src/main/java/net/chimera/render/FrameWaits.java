// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.framegen.FrameGeneration;

/** How long the render thread waits for anything but itself: the GPU, the display and the player's Max Framerate. */
public final class FrameWaits {
    private static long limitedSince;
    private static long limited;

    private FrameWaits() {
    }

    /** The game's own frame limiter starts to sleep. */
    public static void limitStarts() {
        limitedSince = System.nanoTime();
    }

    public static void limitEnds() {
        limited += System.nanoTime() - limitedSince;
    }

    /** All since the last call, of which VulkanMod counted {@code nanos}. */
    public static long take(long nanos) {
        long waited = nanos + limited + FrameGeneration.takeSleptNanos();
        limited = 0;
        return waited;
    }
}
