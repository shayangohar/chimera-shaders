// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import java.util.Locale;

/** How long a chunk reload takes, for the GPU timer: from its start to its last section built or uploaded. */
final class ChunkReloadTimer {
    // VulkanMod holds a section's next rebuild back for 250 ms
    private static final long QUIET_NANOS = 500_000_000L;
    private Object grid;
    private long start;
    private long lastWork;
    private boolean timing;
    private int built;
    private int uploaded;
    private long bytes;

    /**
     * Adds a frame's chunk work; a new {@code grid} of sections is a reload. Returns the report in the first frame
     * after the work has stopped, else null.
     */
    String frame(long now, Object grid, int built, int uploaded, long bytes, int waiting) {
        if (grid != this.grid) {
            this.grid = grid;
            start = lastWork = now;
            timing = grid != null;
            this.built = this.uploaded = 0;
            this.bytes = 0;
        }
        if (!timing) return null;
        this.built += built;
        this.uploaded += uploaded;
        this.bytes += bytes;
        if (built > 0 || uploaded > 0 || waiting > 0) lastWork = now;
        if (this.uploaded == 0 || now - lastWork < QUIET_NANOS) return null;
        timing = false;
        return String.format(Locale.ROOT, "%d sections built, %d uploaded (%.0f MB) in %.2f s", this.built,
                this.uploaded, this.bytes / 1048576.0, (lastWork - start) / 1e9);
    }
}
