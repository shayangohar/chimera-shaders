// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.vulkanmod.render.chunk.WorldRenderer;

import java.util.Locale;

/** How long a chunk reload takes: from its start to its last section built or uploaded. */
public final class ChunkReloadTimer {
    // VulkanMod holds a section's next rebuild back for 250 ms
    private static final long QUIET_NANOS = 500_000_000L;
    /** What is still building by then may be changing blocks, which never end. */
    private static final long LONGEST_NANOS = 30_000_000_000L;
    private static final ChunkReloadTimer LEVEL = new ChunkReloadTimer();
    private Object grid;
    private long start;
    private long lastWork;
    private boolean timing;
    private int built;
    private int uploaded;
    private long bytes;
    private boolean running;

    /** Whether the level's chunks are being reloaded, so that what is drawn now says little of what will be. */
    static boolean running() {
        return LEVEL.runs();
    }

    /** Adds a frame's work on the level's sections: built by the workers, uploaded, and still waiting. */
    public static void levelFrame(int built, int uploaded, long bytes, int waiting) {
        WorldRenderer terrain = WorldRenderer.getInstance();
        if (terrain == null) return;
        String reload = LEVEL.frame(System.nanoTime(), terrain.getSectionGrid(), built, uploaded, bytes, waiting);
        if (reload != null && GpuTimer.ENABLED) {
            ChimeraMod.LOGGER.debug("[chimera] chunk reload: {}, {} builders, fast loading {}", reload,
                    terrain.getTaskDispatcher().getResourcesArray().length, ChunkLoading.fast() ? "on" : "off");
        }
    }

    /**
     * Adds a frame's chunk work; a new {@code grid} of sections is a reload. Returns the report in the first frame
     * after the work has stopped, else null.
     */
    String frame(long now, Object grid, int built, int uploaded, long bytes, int waiting) {
        String report = add(now, grid, built, uploaded, bytes, waiting);
        running = timing && now - start < LONGEST_NANOS;
        return report;
    }

    boolean runs() {
        return running;
    }

    private String add(long now, Object grid, int built, int uploaded, long bytes, int waiting) {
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
