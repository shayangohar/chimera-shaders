// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import static org.lwjgl.vulkan.VK10.VK_QUERY_PIPELINE_STATISTIC_FRAGMENT_SHADER_INVOCATIONS_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUERY_RESULT_64_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUERY_TYPE_PIPELINE_STATISTICS;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkCmdBeginQuery;
import static org.lwjgl.vulkan.VK10.vkCmdEndQuery;
import static org.lwjgl.vulkan.VK10.vkCmdResetQueryPool;
import static org.lwjgl.vulkan.VK10.vkCreateQueryPool;
import static org.lwjgl.vulkan.VK10.vkDestroyQueryPool;
import static org.lwjgl.vulkan.VK10.vkGetQueryPoolResults;

/** A frame slot's opaque terrain fragments and CPU time; Reforged may draw cutout apart from cutout_mipped. */
final class TerrainStatistics {
    private final long[] fragments = new long[2];
    private final long pool;
    private int count;
    private long start;
    long cpuNanos;

    TerrainStatistics(VkDevice device, boolean supported) {
        pool = supported ? createPool(device) : 0;
    }

    private long createPool(VkDevice device) {
        try (var stack = MemoryStack.stackPush()) {
            var info = VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                    .queryType(VK_QUERY_TYPE_PIPELINE_STATISTICS).queryCount(fragments.length)
                    .pipelineStatistics(VK_QUERY_PIPELINE_STATISTIC_FRAGMENT_SHADER_INVOCATIONS_BIT);
            var handle = stack.mallocLong(1);
            int result = vkCreateQueryPool(device, info, null, handle);
            if (result == VK_SUCCESS) return handle.get(0);
            ChimeraMod.LOGGER.warn("[chimera] terrain fragment counter unavailable: vkCreateQueryPool {}", result);
            return 0;
        }
    }

    void reset(VkCommandBuffer commands) {
        if (pool != 0) vkCmdResetQueryPool(commands, pool, 0, fragments.length);
        count = 0;
        cpuNanos = 0;
    }

    void begin(VkCommandBuffer commands) {
        if (pool != 0 && count < fragments.length) vkCmdBeginQuery(commands, pool, count, 0);
        start = System.nanoTime();
    }

    void end(VkCommandBuffer commands) {
        cpuNanos += System.nanoTime() - start;
        if (pool != 0 && count < fragments.length) vkCmdEndQuery(commands, pool, count);
        count++;
    }

    /** The fragment invocations, or -1 for a missing or partial sample; never stalls for the counter. */
    long read(VkDevice device) {
        if (pool == 0 || count == 0 || count > fragments.length) return -1;
        int result = vkGetQueryPoolResults(device, pool, 0, count, fragments, Long.BYTES, VK_QUERY_RESULT_64_BIT);
        if (result != VK_SUCCESS) return -1;
        return count == 1 ? fragments[0] : fragments[0] + fragments[1];
    }

    void destroy(VkDevice device) {
        if (pool != 0) vkDestroyQueryPool(device, pool, null);
    }
}
