// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.PackBlendPlan;
import net.chimera.testing.HeadlessVulkan;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceFeatures;

final class TerrainOrderTest {
    @Test
    void nearerBoxesPassSeparatedBoxesButNeverNeighboursOrTies() {
        var order = new TerrainOrder();
        for (int size : new int[]{16, 128}) {
            int half = size / 2;
            order.begin(-half, half, half);
            try {
                order.insert(0, 3 * size, 0, 0, size);
                order.insert(1, 2 * size, 0, 0, size);
                order.insert(2, -2 * size, 0, 0, size);
                order.insert(3, 0, 0, 0, size);
                assertEquals(List.of(2, 3, 0, 1), List.of(order.index(0), order.index(1),
                        order.index(2), order.index(3)));
                assertEquals(2, order.moves);
            } finally {
                TerrainOrder.end();
            }
        }
    }

    @Test
    void aSingleBlendedTargetPreventsReordering() {
        var mode = new PackBlendPlan.Mode(true, 1, 1, 1, 1);
        assertTrue(TerrainOrder.opaque(PackBlendPlan.empty()));
        assertFalse(TerrainOrder.opaque(new PackBlendPlan(mode, Map.of(), List.of())));
        assertFalse(TerrainOrder.opaque(new PackBlendPlan(null, Map.of(3, mode), List.of())));
    }

    @Test
    void missingSamplesAreNotZeroes() {
        var times = new GpuTimings();
        times.addTerrain(500_000, 5, 80);
        times.addTerrain(100_000, 1, -1);
        String report = times.report("trial", 1, 2);
        assertTrue(report.contains("CPU 0.300 ms, 3.0 moves, 80 fragment invocations/frame (samples=1)"), report);
        times.reset();
        assertFalse(times.report("trial", 1, 0).contains("opaque terrain"));
    }

    @Test
    void queryPoolSurvivesReuseWithOneOrTwoLayers() {
        HeadlessVulkan.assumeEnabled();
        var creation = new HeadlessVulkan.Creation() {
            @Override
            public int createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo create, PointerBuffer out) {
                var features = VkPhysicalDeviceFeatures.calloc(MemoryStack.stackGet());
                vkGetPhysicalDeviceFeatures(physical, features);
                assumeTrue(features.pipelineStatisticsQuery());
                features.clear();
                create.pEnabledFeatures(features.pipelineStatisticsQuery(true));
                return HeadlessVulkan.Creation.super.createDevice(physical, create, out);
            }
        };
        try (var gpu = new HeadlessVulkan.Device("terrain counters", VK_QUEUE_GRAPHICS_BIT,
                List.of(), physical -> List.of(), creation); var stack = MemoryStack.stackPush()) {
            var stats = new TerrainStatistics(gpu.device(), true);
            try {
                for (int layers : new int[]{2, 1}) {
                    var commands = gpu.begin();
                    stats.reset(commands);
                    for (int i = 0; i < layers; i++) {
                        stats.begin(commands);
                        stats.end(commands);
                    }
                    gpu.submitAndWait(stack);
                    assertEquals(0, stats.read(gpu.device()));
                }
            } finally {
                stats.destroy(gpu.device());
            }
        }
    }
}
