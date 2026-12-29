// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;

import java.nio.ByteBuffer;

import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED;
import static org.lwjgl.vulkan.VK10.VK_REMAINING_ARRAY_LAYERS;
import static org.lwjgl.vulkan.VK10.VK_REMAINING_MIP_LEVELS;
import static org.lwjgl.vulkan.VK10.vkCmdCopyBuffer;
import static org.lwjgl.vulkan.VK10.vkCmdPipelineBarrier;

/**
 * Brings an atlas up to its sprites' counters: a job for each sprite that changed and its tiles, for
 * {@link SpriteShader} to write. Its native memory is written anew for each batch and never grows.
 */
final class SpriteBatch implements AutoCloseable {
    /** Runs {@link SpriteShader} over the buffer and the atlas's levels. */
    interface Kernel {
        void dispatch(VkCommandBuffer commands, int groupsX, int groupsY);
    }

    /** Any stage of a pack's programs can sample the atlas. */
    private static final int READERS = VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
    private static final int TILE_BYTES = SpriteShader.TILE_WORDS * Integer.BYTES;

    private final SpriteLayout layout;
    private final ByteBuffer jobs;
    /** The batch's tiles, moved behind its jobs once those are counted. */
    private final long tiles;
    private int jobCount;
    private int tileCount;

    SpriteBatch(SpriteLayout layout) {
        this.layout = layout;
        jobs = MemoryUtil.memAlloc(layout.jobWords * Integer.BYTES);
        tiles = MemoryUtil.nmemAllocChecked((long) layout.jobWords * Integer.BYTES);
    }

    /** Collects the sprites that changed since the last call; false when none did. */
    boolean collect(SpriteClock clock) {
        jobCount = 0;
        tileCount = 0;
        for (int sprite = 0; sprite < layout.sprites(); sprite++) {
            if (clock.changed(sprite)) add(clock, sprite);
        }
        if (jobCount == 0) return false;
        long start = MemoryUtil.memAddress0(jobs);
        MemoryUtil.memPutInt(start, tileCount);
        MemoryUtil.memPutInt(start + 4, jobCount);
        long bytes = (SpriteShader.HEADER_WORDS + (long) jobCount * SpriteShader.JOB_WORDS) * Integer.BYTES;
        long tileBytes = (long) tileCount * TILE_BYTES;
        MemoryUtil.memCopy(tiles, start + bytes, tileBytes);
        jobs.limit((int) (bytes + tileBytes));
        return true;
    }

    private void add(SpriteClock clock, int index) {
        AnimatedSprite sprite = layout.sprite(index);
        boolean blending = clock.blending(index);
        long job = MemoryUtil.memAddress0(jobs)
                + (SpriteShader.HEADER_WORDS + (long) jobCount * SpriteShader.JOB_WORDS) * Integer.BYTES;
        MemoryUtil.memPutInt(job, clock.currentTexel(index));
        MemoryUtil.memPutInt(job + 4, clock.nextTexel(index));
        for (int word = 0; word < SpriteLayout.FRACTION_WORDS; word++) {
            MemoryUtil.memPutInt(job + 8 + word * 4L, blending ? clock.fraction(index, word) : 0);
        }
        MemoryUtil.memPutInt(job + 20, sprite.x() | sprite.y() << 16);
        MemoryUtil.memPutInt(job + 24, sprite.width() | sprite.height() << 16);
        for (int level = 0; level < sprite.levels(); level++) {
            int count = SpriteShader.tiles(sprite.width() >> level, sprite.height() >> level);
            for (int number = 0; number < count; number++) {
                long tile = tiles + (long) tileCount++ * TILE_BYTES;
                MemoryUtil.memPutInt(tile, jobCount);
                MemoryUtil.memPutInt(tile + 4, number | level << 32 - SpriteShader.LEVEL_BITS);
            }
        }
        jobCount++;
    }

    /** The batch's jobs for the caller to stage. */
    ByteBuffer jobs() {
        return jobs;
    }

    /**
     * Records the batch, with {@link #jobs} at {@code jobsOffset} of the buffer {@code staged}. The atlas goes from
     * {@code layoutBefore} to shader-readable. The barriers before the writes wait for all that may still read the
     * atlas or the buffer, or write them, in this submission or an earlier one.
     */
    void record(VkCommandBuffer commands, long buffer, long staged, long jobsOffset, long atlas, int layoutBefore,
            Kernel kernel) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, 0,
                    memory(stack, VK_ACCESS_TRANSFER_WRITE_BIT, VK_ACCESS_TRANSFER_WRITE_BIT), null, null);
            vkCmdCopyBuffer(commands, staged, buffer, VkBufferCopy.calloc(1, stack).srcOffset(jobsOffset)
                    .dstOffset((long) layout.jobs * Integer.BYTES).size(jobs.limit()));
            vkCmdPipelineBarrier(commands, READERS | VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                    memory(stack, VK_ACCESS_TRANSFER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT), null,
                    atlas(stack, atlas, layoutBefore, VK_IMAGE_LAYOUT_GENERAL,
                            VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_WRITE_BIT));
            kernel.dispatch(commands, Math.min(tileCount, SpriteShader.ROW),
                    (tileCount + SpriteShader.ROW - 1) / SpriteShader.ROW);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    READERS | VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null,
                    atlas(stack, atlas, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                            VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT));
        }
    }

    private static VkMemoryBarrier.Buffer memory(MemoryStack stack, int written, int used) {
        return VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(written).dstAccessMask(used);
    }

    private static VkImageMemoryBarrier.Buffer atlas(MemoryStack stack, long atlas, int before, int after,
            int written, int used) {
        return VkImageMemoryBarrier.calloc(1, stack).sType$Default().oldLayout(before).newLayout(after)
                .srcAccessMask(written).dstAccessMask(used).srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(atlas)
                .subresourceRange(range -> range.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .levelCount(VK_REMAINING_MIP_LEVELS).layerCount(VK_REMAINING_ARRAY_LAYERS));
    }

    /** A recorded batch keeps nothing of this memory. */
    @Override
    public void close() {
        MemoryUtil.memFree(jobs);
        MemoryUtil.nmemFree(tiles);
    }
}
