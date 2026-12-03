// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.vulkan.texture.VulkanImage;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkImageMemoryBarrier;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_COLOR_ATTACHMENT_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16B16A16_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED;
import static org.lwjgl.vulkan.VK10.VK_REMAINING_ARRAY_LAYERS;
import static org.lwjgl.vulkan.VK10.VK_REMAINING_MIP_LEVELS;

/** One barrier per image that changes layout, with Reforged 0.3.5's masks, under the union of their stages. */
final class ImageLayoutBatchTest {
    @Test
    void eachMovingImageGetsVulkanModsBarrier() {
        VulkanImage sampled = image(VK_FORMAT_R16G16B16A16_SFLOAT, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        VulkanImage drawing = image(VK_FORMAT_R16G16B16A16_SFLOAT, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        VulkanImage depth = image(VK_FORMAT_D32_SFLOAT, VK_IMAGE_LAYOUT_UNDEFINED);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ImageLayoutBatch batch = new ImageLayoutBatch(stack, 4)
                    .add(sampled, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .add(drawing, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .add(sampled, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .add(depth, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            assertEquals(2, batch.size(), "an image in place or already queued adds nothing");

            VkImageMemoryBarrier color = batch.barrier(0);
            assertEquals(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, color.oldLayout());
            assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, color.newLayout());
            assertEquals(VK_ACCESS_SHADER_READ_BIT, color.srcAccessMask());
            assertEquals(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT,
                    color.dstAccessMask());
            assertEquals(VK_IMAGE_ASPECT_COLOR_BIT, color.subresourceRange().aspectMask());
            assertEquals(VK_QUEUE_FAMILY_IGNORED, color.srcQueueFamilyIndex());
            assertEquals(VK_QUEUE_FAMILY_IGNORED, color.dstQueueFamilyIndex());
            assertEquals(0, color.subresourceRange().baseMipLevel());
            assertEquals(VK_REMAINING_MIP_LEVELS, color.subresourceRange().levelCount());
            assertEquals(0, color.subresourceRange().baseArrayLayer());
            assertEquals(VK_REMAINING_ARRAY_LAYERS, color.subresourceRange().layerCount());

            VkImageMemoryBarrier depthBarrier = batch.barrier(1);
            assertEquals(VK_IMAGE_LAYOUT_UNDEFINED, depthBarrier.oldLayout());
            assertEquals(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL, depthBarrier.newLayout());
            assertEquals(0, depthBarrier.srcAccessMask());
            assertEquals(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                    depthBarrier.dstAccessMask());
            assertEquals(VK_IMAGE_ASPECT_DEPTH_BIT, depthBarrier.subresourceRange().aspectMask());

            assertEquals(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                    batch.sourceStages());
            assertEquals(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
                    | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT, batch.destinationStages(), "0.3.5's depth row");
            assertEquals(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, sampled.getCurrentLayout(),
                    "nothing moves before the barrier is recorded");
        }
    }

    @Test
    void recordingPassesOnlyTheQueuedBarriersThenMovesTheImages() {
        VulkanImage sampled = image(VK_FORMAT_R16G16B16A16_SFLOAT, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        VulkanImage depth = image(VK_FORMAT_D32_SFLOAT, VK_IMAGE_LAYOUT_UNDEFINED);
        List<int[]> calls = new ArrayList<>();
        ImageLayoutBatch.Recorder capture = (source, destination, barriers) -> {
            assertEquals(barriers.get(0).oldLayout(), sampled.getCurrentLayout(), "moved before its barrier");
            calls.add(new int[] {source, destination, barriers.remaining()});
        };
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ImageLayoutBatch batch = new ImageLayoutBatch(stack, 4)
                    .add(sampled, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .add(depth, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            batch.record(capture);
            assertArrayEquals(new int[] {VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                    VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
                            | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT, 2}, calls.get(0));
            assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, sampled.getCurrentLayout());
            assertEquals(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL, depth.getCurrentLayout());

            batch.record(capture);
            assertEquals(1, calls.size(), "an empty batch records nothing");

            batch.add(sampled, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL).record(capture);
            assertArrayEquals(new int[] {VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 1}, calls.get(1), "a reused batch starts empty");
            assertEquals(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, sampled.getCurrentLayout());
        }
    }

    /** The constants javap shows in Reforged 0.3.5's transitionImageLayout: {layout, stage, access}. */
    @Test
    void tablesMatchReforged035() {
        int[][] sources = {{VK_IMAGE_LAYOUT_UNDEFINED, 8192, 0}, {VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, 8192, 0},
                {VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 4096, 4096}, {VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, 4096, 2048},
                {VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 128, 32},
                {VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, 1024, 256},
                {VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL, 768, 1536}};
        for (int[] row : sources) {
            assertEquals(row[1], ImageLayoutBatch.sourceStage(row[0]), "source stage of " + row[0]);
            assertEquals(row[2], ImageLayoutBatch.sourceAccess(row[0]), "source access of " + row[0]);
        }
        int[][] destinations = {{VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 4096, 4096},
                {VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, 4096, 2048}, {VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 128, 32},
                {VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, 1024, 384},
                {VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL, 768, 1536},
                {VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, 8192, 0}};
        for (int[] row : destinations) {
            assertEquals(row[1], ImageLayoutBatch.destinationStage(row[0]), "destination stage of " + row[0]);
            assertEquals(row[2], ImageLayoutBatch.destinationAccess(row[0]), "destination access of " + row[0]);
        }
        assertThrows(IllegalStateException.class, () -> ImageLayoutBatch.destinationStage(VK_IMAGE_LAYOUT_UNDEFINED));
    }

    @Test
    void conflictingOrUnknownLayoutsAreRefused() {
        VulkanImage sampled = image(VK_FORMAT_R16G16B16A16_SFLOAT, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        VulkanImage storage = image(VK_FORMAT_R16G16B16A16_SFLOAT, VK_IMAGE_LAYOUT_GENERAL);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ImageLayoutBatch batch = new ImageLayoutBatch(stack, 2)
                    .add(sampled, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            assertThrows(IllegalArgumentException.class,
                    () -> batch.add(sampled, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL));
            assertThrows(IllegalArgumentException.class,
                    () -> batch.add(sampled, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), "back to where it is");
            assertThrows(IllegalStateException.class,
                    () -> batch.add(storage, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), "VulkanMod has no GENERAL row");
        }
    }

    private static VulkanImage image(int format, int layout) {
        try {
            var constructor = VulkanImage.class.getDeclaredConstructor(VulkanImage.Builder.class);
            constructor.setAccessible(true);
            VulkanImage image = constructor.newInstance(VulkanImage.builder(16, 16).setFormat(format));
            image.setCurrentLayout(layout);
            return image;
        } catch (ReflectiveOperationException failure) {
            throw new RuntimeException(failure);
        }
    }
}
