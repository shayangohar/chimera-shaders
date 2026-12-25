// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.upscale;

import org.lwjgl.vulkan.VkCommandBuffer;

/** One upscaler made for a fixed render and window size. */
public interface UpscaleInstance extends AutoCloseable {
    /**
     * Records the upscale into {@code command}, or throws. The inputs must be sampled images in
     * SHADER_READ_ONLY_OPTIMAL and the output a storage image in GENERAL; they are left as they were found.
     */
    void evaluate(VkCommandBuffer command, UpscaleFrame frame);

    /** Whether it sharpens by the frame's sharpness; Chimera sharpens after one that doesn't. */
    default boolean sharpens() {
        return false;
    }

    /** Releases it; the GPU must be done with every evaluate recorded. */
    @Override
    void close();
}
