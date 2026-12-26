// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.testing;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;

import java.nio.LongBuffer;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.lwjgl.vulkan.VK10.*;

/** A device-local image with a view of {@code viewAspect}, such as a depth-stencil image's depth, as in game. */
public final class GpuImage implements AutoCloseable {
    private final VkDevice device;
    public final int format;
    public final int width;
    public final int height;
    private final int aspect;
    public final int viewAspect;
    public final long image;
    private final long memory;
    public final long view;

    public GpuImage(HeadlessVulkan.Device gpu, int format, int width, int height, int usage, int aspect,
            int viewAspect) {
        this.device = gpu.device();
        this.format = format;
        this.width = width;
        this.height = height;
        this.aspect = aspect;
        this.viewAspect = viewAspect;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            ok(vkCreateImage(device, VkImageCreateInfo.calloc(stack).sType$Default().imageType(VK_IMAGE_TYPE_2D)
                    .format(format).extent(extent -> extent.set(width, height, 1)).mipLevels(1).arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL).usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED), null,
                    handle));
            image = handle.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device, image, requirements);
            memory = gpu.allocate(stack, requirements, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            ok(vkBindImageMemory(device, image, memory, 0));
            ok(vkCreateImageView(device, VkImageViewCreateInfo.calloc(stack).sType$Default().image(image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D).format(format)
                    .subresourceRange(range -> range.aspectMask(viewAspect).levelCount(1).layerCount(1)), null,
                    handle));
            view = handle.get(0);
        }
    }

    public VkImageSubresourceRange range(MemoryStack stack) {
        return VkImageSubresourceRange.calloc(stack).aspectMask(aspect).levelCount(1).layerCount(1);
    }

    /** The whole image's view aspect, for a copy to or from a tightly packed buffer. */
    public VkBufferImageCopy.Buffer region(MemoryStack stack) {
        return VkBufferImageCopy.calloc(1, stack)
                .imageSubresource(layers -> layers.aspectMask(viewAspect).layerCount(1))
                .imageExtent(extent -> extent.set(width, height, 1));
    }

    public void transition(MemoryStack stack, VkCommandBuffer command, int from, int to) {
        transition(stack, command, image, range(stack), from, to);
    }

    /** For an image made elsewhere, as a swapchain's are. */
    public static void transition(MemoryStack stack, VkCommandBuffer command, long image,
            VkImageSubresourceRange range, int from, int to) {
        vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0,
                null, null, VkImageMemoryBarrier.calloc(1, stack).sType$Default().oldLayout(from).newLayout(to)
                        .srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .image(image).subresourceRange(range));
    }

    @Override
    public void close() {
        vkDestroyImageView(device, view, null);
        vkDestroyImage(device, image, null);
        vkFreeMemory(device, memory, null);
    }
}
