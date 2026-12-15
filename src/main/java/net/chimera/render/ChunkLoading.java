// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.config.ChimeraConfig;

/**
 * Loads chunks as Sodium paces them. VulkanMod limits a frame's section builds and uploads by time and by count, and
 * the counts run out first, which ties loading to the frame rate; Fast Chunk Loading leaves only the time.
 */
public final class ChunkLoading {
    private ChunkLoading() {
    }

    static boolean fast() {
        return ChimeraConfig.get().fastChunkLoading();
    }

    /** VulkanMod's {@code count} of sections for one frame, or no count under Fast Chunk Loading. */
    public static int perFrame(int count) {
        return fast() ? Integer.MAX_VALUE : count;
    }

    /** The builder threads Auto starts, where VulkanMod would start {@code host}. */
    public static int builders(int host) {
        return fast() ? Math.max(host, sodiumBuilders(Runtime.getRuntime().availableProcessors())) : host;
    }

    /** Sodium's ChunkBuilder.getOptimalThreadCount. */
    static int sodiumBuilders(int processors) {
        return Math.clamp(Math.max(processors / 3, processors - 6), 1, 10);
    }
}
