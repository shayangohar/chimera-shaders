// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.TargetSpec;
import net.chimera.testing.HeadlessVulkan;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Mip chain sizing, and a headless Vulkan run of the blit chain
 * PackPostTargets records before a program that declares colortexNMipmapEnabled.
 */
final class PackMipChainTest {
    private static final int FORMAT = VK_FORMAT_R16G16B16A16_SFLOAT;

    @Test
    void chainSizing() {
        assertTrue(spec(1920, 1080, true).mipLevels() == 11, "1080p chain");
        assertTrue(spec(2560, 1440, true).mipLevels() == 12, "1440p chain");
        assertTrue(spec(1, 1, true).mipLevels() == 1, "1x1 chain");
        assertTrue(spec(37, 5, true).mipLevels() == 6, "odd chain");
        assertTrue(spec(1920, 1080, false).mipLevels() == 1, "unmipmapped target");
    }

    @Test
    void headlessBlitChain() {
        HeadlessVulkan.assumeEnabled();
        try (Gpu gpu = new Gpu()) {
            // odd extents exercise the floor-halving the chain shares with glGenerateMipmap
            gpu.verifyConstantChain(37, 5);
            gpu.verifyAverage();
            gpu.verifyEveryTexelCounts(5, 1);
            gpu.verifyEveryTexelCounts(3, 3);
            gpu.verifyMiddleCounts();
            gpu.verifyRowsCountAlike(240, 135);
        }
    }

    /** One image a format serves every target of a frame, so it only grows. */
    @Test
    void scratchIsSharedAndGrows() {
        List<String> made = new ArrayList<>();
        MipScratch scratch = new MipScratch((format, width, height) -> {
            made.add(format + " " + width + "x" + height);
            return image(format, width, height, 1);
        });
        VulkanImage first = scratch.of(image(FORMAT, 80, 45, 7));
        assertSame(first, scratch.of(image(FORMAT, 80, 45, 7)));
        assertSame(first, scratch.of(image(FORMAT, 40, 25, 6)), "a smaller level fits");
        assertNull(scratch.of(image(FORMAT, 64, 64, 7)), "nothing to halve through it");
        assertNull(scratch.of(image(VK_FORMAT_R32_UINT, 80, 45, 7)), "integers are not averaged");
        VulkanImage grown = scratch.of(image(FORMAT, 30, 101, 7));
        assertNotSame(first, grown);
        assertSame(grown, scratch.of(image(FORMAT, 80, 45, 7)), "it keeps the width it had");
        scratch.of(image(VK_FORMAT_R8G8B8A8_UNORM, 80, 45, 7));
        assertEquals(List.of(FORMAT + " 80x44", FORMAT + " 80x100", VK_FORMAT_R8G8B8A8_UNORM + " 80x44"), made);
    }

    /** An image object with no Vulkan image behind it. */
    private static VulkanImage image(int format, int width, int height, int levels) {
        try {
            var constructor = VulkanImage.class.getDeclaredConstructor(VulkanImage.Builder.class);
            constructor.setAccessible(true);
            return constructor.newInstance(VulkanImage.builder(width, height).setFormat(format).setMipLevels(levels));
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    @Test
    void scratchSizing() {
        assertArrayEquals(new int[] {80, 44}, MipScratch.size(2560, 1440, 12), "the first odd level is 80x45");
        assertArrayEquals(new int[] {240, 134}, MipScratch.size(1920, 1080, 11), "the first odd level is 240x135");
        assertArrayEquals(new int[] {84, 48}, MipScratch.size(1367, 769, 11), "an odd window, once it is small");
        assertNull(MipScratch.size(2048, 1024, 12), "a power of two halves evenly to the end");
        assertNull(MipScratch.size(4, 6, 2), "the last level is not halved");
    }

    private static TargetSpec spec(int width, int height, boolean mipmapped) {
        return new TargetSpec(0, FORMAT, width, height, true, null, false, false, mipmapped, false, List.of());
    }

    private static void ok(int result) {
        assertTrue(result == VK_SUCCESS, "Vulkan result " + result);
    }

    /** The headless device, with what the chain needs checked. */
    private static final class Gpu implements AutoCloseable {
        private final HeadlessVulkan.Device gpu;
        private final VkDevice device;
        private final VkCommandBuffer command;

        Gpu() {
            // vkCmdBlitImage requires a graphics queue
            gpu = new HeadlessVulkan.Device("Chimera mip chain test", VK_QUEUE_GRAPHICS_BIT);
            device = gpu.device();
            command = gpu.command();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkFormatProperties properties = VkFormatProperties.calloc(stack);
                vkGetPhysicalDeviceFormatProperties(gpu.physical(), FORMAT, properties);
                int required = VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT
                        | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
                assertTrue((properties.optimalTilingFeatures() & required) == required, "RGBA16F blit support");
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        /** A constant level 0 must reach every level; untouched levels keep the poison value. */
        void verifyConstantChain(int width, int height) {
            int levels = spec(width, height, true).mipLevels();
            float[][] read = run(width, height, levels, null, new float[] {2.0f, 0.5f, -1.0f, 1.0f});
            for (int level = 0; level < levels; level++) {
                float[] texels = read[level];
                for (int i = 0; i < texels.length; i += 4) {
                    assertTrue(texels[i] == 2.0f && texels[i + 1] == 0.5f && texels[i + 2] == -1.0f
                                    && texels[i + 3] == 1.0f,
                            "level " + level + " texel " + i / 4 + " was not generated");
                }
            }
        }

        /** Two texels average into the 1x1 level, as a linear downsample does. */
        void verifyAverage() {
            float[][] read = run(2, 1, 2, new float[] {0, 0, 0, 1, 4, 8, 16, 1}, null);
            float[] top = read[1];
            assertTrue(top[0] == 2.0f && top[1] == 4.0f && top[2] == 8.0f && top[3] == 1.0f,
                    "1x1 level is not the linear average: " + Arrays.toString(top));
        }

        /** Each texel has at least half its share of the last level, where one linear blit gives some none. */
        void verifyEveryTexelCounts(int width, int height) {
            int count = width * height;
            for (int texel = 0; texel < count; texel++) {
                float[] seed = new float[count * 4];
                seed[texel * 4] = count;
                float[][] read = run(width, height, spec(width, height, true).mipLevels(), seed, null);
                assertEquals(1, read[read.length - 1][0], 0.5, "texel " + texel + " of " + width + "x" + height);
            }
        }

        /** The middle of a 2560x1440 screen, from its level of 80x45 on, a tenth across and a ninth down. */
        void verifyMiddleCounts() {
            float[] seed = new float[80 * 45 * 4];
            for (int y = 20; y < 25; y++) for (int x = 36; x < 44; x++) seed[(y * 80 + x) * 4] = 1;
            float[][] read = run(80, 45, spec(80, 45, true).mipLevels(), seed, null);
            assertEquals(1 / 90.0, read[read.length - 1][0], 0.003, "the middle's share of the last level");
        }

        /** With every other row lit each level is half lit all over, the middle ones too, which some packs read. */
        void verifyRowsCountAlike(int width, int height) {
            float[] seed = new float[width * height * 4];
            for (int at = 0; at < seed.length; at += 4) seed[at] = at / 4 / width % 2;
            float[][] read = run(width, height, spec(width, height, true).mipLevels(), seed, null);
            for (int level = 1; level < read.length; level++) {
                for (int at = 0; at < read[level].length; at += 4) {
                    assertEquals(0.5, read[level][at], 0.05, "level " + level + " texel " + at / 4);
                }
            }
        }

        /** Seeds level 0 (texels or a clear), poisons the rest, records the chain, reads every level. */
        private float[][] run(int width, int height, int levels, float[] texels, float[] clear) {
            long image = 0, memory = 0, buffer = 0, bufferMemory = 0, scratch = 0, scratchMemory = 0;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer handle = stack.mallocLong(1);
                image = createImage(stack, handle, width, height, levels);
                VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
                vkGetImageMemoryRequirements(device, image, requirements);
                memory = gpu.allocate(stack, requirements, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
                ok(vkBindImageMemory(device, image, memory, 0));
                int[] even = MipScratch.size(width, height, levels);
                if (even != null) {
                    scratch = createImage(stack, handle, even[0], even[1], 1);
                    vkGetImageMemoryRequirements(device, scratch, requirements);
                    scratchMemory = gpu.allocate(stack, requirements, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
                    ok(vkBindImageMemory(device, scratch, scratchMemory, 0));
                }

                long bytes = chainBytes(width, height, levels);
                ok(vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack).sType$Default().size(bytes)
                        .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                        .sharingMode(VK_SHARING_MODE_EXCLUSIVE), null, handle));
                buffer = handle.get(0);
                VkMemoryRequirements bufferRequirements = VkMemoryRequirements.calloc(stack);
                vkGetBufferMemoryRequirements(device, buffer, bufferRequirements);
                bufferMemory = gpu.allocate(stack, bufferRequirements,
                        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
                ok(vkBindBufferMemory(device, buffer, bufferMemory, 0));
                PointerBuffer pointer = stack.mallocPointer(1);
                ok(vkMapMemory(device, bufferMemory, 0, bytes, 0, pointer));
                ByteBuffer mapped = MemoryUtil.memByteBuffer(pointer.get(0), (int) bytes);
                if (texels != null) {
                    for (int i = 0; i < texels.length; i++) mapped.putShort(i * 2, Float.floatToFloat16(texels[i]));
                }

                ok(vkResetCommandBuffer(command, 0));
                ok(vkBeginCommandBuffer(command, VkCommandBufferBeginInfo.calloc(stack).sType$Default()));
                recordPoison(stack, image, levels);
                if (texels != null) {
                    VkBufferImageCopy.Buffer upload = VkBufferImageCopy.calloc(1, stack);
                    upload.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                    upload.get(0).imageExtent().set(width, height, 1);
                    vkCmdCopyBufferToImage(command, buffer, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, upload);
                } else {
                    VkImageSubresourceRange.Buffer base = VkImageSubresourceRange.calloc(1, stack);
                    base.get(0).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
                    VkClearColorValue value = VkClearColorValue.calloc(stack).float32(stack.floats(clear));
                    vkCmdClearColorImage(command, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, value, base);
                }
                barrier(stack, image, 0, 1, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT);

                PackTargetImages.recordMipChain(stack, command, image, width, height, levels, VK_FILTER_LINEAR,
                        scratch);

                barrier(stack, image, 0, levels, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_ACCESS_SHADER_READ_BIT,
                        VK_ACCESS_TRANSFER_READ_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT);
                vkCmdCopyImageToBuffer(command, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer,
                        readbackRegions(stack, width, height, levels));
                vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0,
                        VkMemoryBarrier.calloc(1, stack).sType$Default()
                                .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT),
                        null, null);
                gpu.submitAndWait(stack);

                float[][] result = readLevels(mapped, width, height, levels);
                vkUnmapMemory(device, bufferMemory);
                return result;
            } finally {
                if (buffer != 0) vkDestroyBuffer(device, buffer, null);
                if (bufferMemory != 0) vkFreeMemory(device, bufferMemory, null);
                if (image != 0) vkDestroyImage(device, image, null);
                if (memory != 0) vkFreeMemory(device, memory, null);
                if (scratch != 0) vkDestroyImage(device, scratch, null);
                if (scratchMemory != 0) vkFreeMemory(device, scratchMemory, null);
            }
        }

        private long createImage(MemoryStack stack, LongBuffer handle, int width, int height, int levels) {
            ok(vkCreateImage(device, VkImageCreateInfo.calloc(stack).sType$Default()
                    .imageType(VK_IMAGE_TYPE_2D).format(FORMAT).extent(e -> e.set(width, height, 1))
                    .mipLevels(levels).arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                            | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED),
                    null, handle));
            return handle.get(0);
        }

        /** Staging bytes for every level of the chain, packed back to back. */
        private static long chainBytes(int width, int height, int levels) {
            long bytes = 0;
            for (int level = 0; level < levels; level++) {
                bytes += (long) Math.max(1, width >> level) * Math.max(1, height >> level) * 8;
            }
            return bytes;
        }

        /** Clears every level to the poison value, then orders level 0 for its seed write. */
        private void recordPoison(MemoryStack stack, long image, int levels) {
            barrier(stack, image, 0, levels, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    0, VK_ACCESS_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT);
            VkImageSubresourceRange.Buffer all = VkImageSubresourceRange.calloc(1, stack);
            all.get(0).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(levels).layerCount(1);
            VkClearColorValue poison = VkClearColorValue.calloc(stack).float32(stack.floats(-7, -7, -7, -7));
            vkCmdClearColorImage(command, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, poison, all);
            barrier(stack, image, 0, 1, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_ACCESS_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT);
        }

        /** One copy region per level, at the offsets {@link #chainBytes} packs them to. */
        private static VkBufferImageCopy.Buffer readbackRegions(MemoryStack stack, int width, int height,
                                                                int levels) {
            VkBufferImageCopy.Buffer readback = VkBufferImageCopy.calloc(levels, stack);
            long offset = 0;
            for (int level = 0; level < levels; level++) {
                int levelWidth = Math.max(1, width >> level);
                int levelHeight = Math.max(1, height >> level);
                readback.get(level).bufferOffset(offset);
                readback.get(level).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(level).layerCount(1);
                readback.get(level).imageExtent().set(levelWidth, levelHeight, 1);
                offset += (long) levelWidth * levelHeight * 8;
            }
            return readback;
        }

        /** Decodes every staged level from half floats. */
        private static float[][] readLevels(ByteBuffer mapped, int width, int height, int levels) {
            float[][] result = new float[levels][];
            int at = 0;
            for (int level = 0; level < levels; level++) {
                int count = Math.max(1, width >> level) * Math.max(1, height >> level) * 4;
                result[level] = new float[count];
                for (int i = 0; i < count; i++, at += 2) {
                    result[level][i] = Float.float16ToFloat(mapped.getShort(at));
                }
            }
            return result;
        }

        private void barrier(MemoryStack stack, long image, int baseLevel, int levels, int oldLayout,
                             int newLayout, int sourceAccess, int destinationAccess, int sourceStage) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack).sType$Default()
                    .oldLayout(oldLayout).newLayout(newLayout).image(image)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .srcAccessMask(sourceAccess).dstAccessMask(destinationAccess);
            barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(baseLevel).levelCount(levels).layerCount(1);
            vkCmdPipelineBarrier(command, sourceStage, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
        }

        @Override
        public void close() {
            gpu.close();
        }
    }
}
