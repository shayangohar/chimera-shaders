// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;

import static org.lwjgl.system.MemoryUtil.memByteBuffer;
import static org.lwjgl.vulkan.VK10.*;

/** Upscales a flat colour through DLSS and reads back the centre pixel, which proves the bindings on a GPU. */
public final class DlssSelfTest {
    public static final float[] COLOUR = {0.25f, 0.5f, 0.75f, 1.0f};
    private static final int FRAMES = 8;

    /** Records commands on a device and waits for the GPU to run them. */
    public interface Commands {
        VkCommandBuffer begin();

        void submitAndWait();
    }

    private DlssSelfTest() {}

    /** The output's centre pixel after a few frames of a flat colour at {@code quality}'s render size. */
    public static float[] run(Ngx ngx, Commands commands, int displayWidth, int displayHeight, Ngx.Quality quality) {
        Ngx.RenderSize size = ngx.renderSize(displayWidth, displayHeight, quality);
        VkDevice device = ngx.device;
        try (MemoryStack stack = MemoryStack.stackPush();
                Target colour = new Target(device, VK_FORMAT_R16G16B16A16_SFLOAT, size.width(), size.height(),
                        VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
                Target depth = new Target(device, VK_FORMAT_D32_SFLOAT, size.width(), size.height(),
                        VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
                Target motion = new Target(device, VK_FORMAT_R16G16_SFLOAT, size.width(), size.height(),
                        VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
                Target output = new Target(device, VK_FORMAT_R16G16B16A16_SFLOAT, displayWidth, displayHeight,
                        VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
                Readback readback = new Readback(device, (long) displayWidth * displayHeight * 8)) {
            VkCommandBuffer command = commands.begin();
            clearInputs(stack, command, colour, depth, motion);
            barrier(stack, command, output, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
            try (DlssFeature dlss = DlssFeature.create(ngx, command, size.width(), size.height(), displayWidth,
                    displayHeight, quality, DlssFeature.FLAG_LOW_RES_MOTION_VECTORS)) {
                commands.submitAndWait();
                for (int frame = 0; frame < FRAMES; frame++) {
                    command = commands.begin();
                    Ngx.check("DLSS evaluate", dlss.evaluate(command, new DlssFeature.Frame(colour.ngx(),
                            depth.ngx(), motion.ngx(), output.ngx(), 0, 0, 1, 1, frame == 0)));
                    commands.submitAndWait();
                }
            }
            command = commands.begin();
            barrier(stack, command, output, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            vkCmdCopyImageToBuffer(command, output.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, readback.buffer,
                    VkBufferImageCopy.calloc(1, stack).imageSubresource(layers -> layers
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1))
                            .imageExtent(extent -> extent.set(displayWidth, displayHeight, 1)));
            commands.submitAndWait();
            int pixel = ((displayHeight / 2) * displayWidth + displayWidth / 2) * 8;
            float[] centre = new float[4];
            for (int channel = 0; channel < 4; channel++) {
                centre[channel] = Float.float16ToFloat(readback.mapped.getShort(pixel + channel * 2));
            }
            return centre;
        }
    }

    /** Clears the colour to COLOUR, depth to far and motion to none, and leaves them ready to sample. */
    private static void clearInputs(MemoryStack stack, VkCommandBuffer command, Target colour, Target depth,
            Target motion) {
        for (Target input : List.of(colour, depth, motion)) {
            barrier(stack, command, input, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        }
        vkCmdClearColorImage(command, colour.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VkClearColorValue.calloc(stack).float32(stack.floats(COLOUR)), colour.range(stack));
        vkCmdClearColorImage(command, motion.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VkClearColorValue.calloc(stack), motion.range(stack));
        vkCmdClearDepthStencilImage(command, depth.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VkClearDepthStencilValue.calloc(stack).depth(1.0f), depth.range(stack));
        for (Target input : List.of(colour, depth, motion)) {
            barrier(stack, command, input, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
    }

    private static void barrier(MemoryStack stack, VkCommandBuffer command, Target target, int from, int to) {
        vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0,
                null, null, VkImageMemoryBarrier.calloc(1, stack).sType$Default().oldLayout(from).newLayout(to)
                        .srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .image(target.image).subresourceRange(target.range(stack)));
    }

    private static long allocate(VkDevice device, MemoryStack stack, VkMemoryRequirements requirements,
            int properties) {
        VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.calloc(stack);
        vkGetPhysicalDeviceMemoryProperties(device.getPhysicalDevice(), memory);
        for (int type = 0; type < memory.memoryTypeCount(); type++) {
            if ((requirements.memoryTypeBits() & (1 << type)) != 0
                    && (memory.memoryTypes(type).propertyFlags() & properties) == properties) {
                LongBuffer handle = stack.mallocLong(1);
                ok(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(stack).sType$Default()
                        .allocationSize(requirements.size()).memoryTypeIndex(type), null, handle));
                return handle.get(0);
            }
        }
        throw new IllegalStateException("no memory type with properties " + properties);
    }

    private static void ok(int result) {
        if (result != VK_SUCCESS) throw new IllegalStateException("Vulkan result " + result);
    }

    /** A device-local image and its view. */
    private static final class Target implements AutoCloseable {
        private final VkDevice device;
        private final int format;
        private final int width;
        private final int height;
        private final int aspect;
        final long image;
        private final long memory;
        private final long view;

        Target(VkDevice device, int format, int width, int height, int usage, int aspect) {
            this.device = device;
            this.format = format;
            this.width = width;
            this.height = height;
            this.aspect = aspect;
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
                memory = allocate(device, stack, requirements, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
                ok(vkBindImageMemory(device, image, memory, 0));
                ok(vkCreateImageView(device, VkImageViewCreateInfo.calloc(stack).sType$Default().image(image)
                        .viewType(VK_IMAGE_VIEW_TYPE_2D).format(format).subresourceRange(range(stack)), null,
                        handle));
                view = handle.get(0);
            }
        }

        VkImageSubresourceRange range(MemoryStack stack) {
            return VkImageSubresourceRange.calloc(stack).aspectMask(aspect).levelCount(1).layerCount(1);
        }

        DlssFeature.Image ngx() {
            return new DlssFeature.Image(view, image, format, width, height, aspect);
        }

        @Override
        public void close() {
            vkDestroyImageView(device, view, null);
            vkDestroyImage(device, image, null);
            vkFreeMemory(device, memory, null);
        }
    }

    /** A host-visible buffer the output is copied into. */
    private static final class Readback implements AutoCloseable {
        private final VkDevice device;
        final long buffer;
        private final long memory;
        final ByteBuffer mapped;

        Readback(VkDevice device, long bytes) {
            this.device = device;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer handle = stack.mallocLong(1);
                ok(vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack).sType$Default().size(bytes)
                        .usage(VK_BUFFER_USAGE_TRANSFER_DST_BIT).sharingMode(VK_SHARING_MODE_EXCLUSIVE), null,
                        handle));
                buffer = handle.get(0);
                VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
                vkGetBufferMemoryRequirements(device, buffer, requirements);
                memory = allocate(device, stack, requirements,
                        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
                ok(vkBindBufferMemory(device, buffer, memory, 0));
                PointerBuffer pointer = stack.mallocPointer(1);
                ok(vkMapMemory(device, memory, 0, bytes, 0, pointer));
                mapped = memByteBuffer(pointer.get(0), (int) bytes);
            }
        }

        @Override
        public void close() {
            vkUnmapMemory(device, memory);
            vkDestroyBuffer(device, buffer, null);
            vkFreeMemory(device, memory, null);
        }
    }
}
