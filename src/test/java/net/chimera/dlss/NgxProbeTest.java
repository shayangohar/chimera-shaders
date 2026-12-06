// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.testing.HeadlessVulkan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.system.MemoryUtil.memByteBuffer;
import static org.lwjgl.vulkan.VK10.*;

/** NGX and DLSS on a headless device: the core's signatures, struct layouts and vtable slots, on a real GPU. */
class NgxProbeTest {
    private static final int DISPLAY_WIDTH = 2560;
    private static final int DISPLAY_HEIGHT = 1440;
    /** The pack image's quadrants in memory order, top-left to bottom-right, as RGB bytes. */
    private static final int[][] QUADRANTS = {{200, 40, 40}, {40, 200, 40}, {40, 40, 200}, {160, 160, 160}};
    /** DLSS's LDR mode works in 8 bits; a flat area may move a few steps. */
    private static final int TOLERANCE = 6;

    /** The adapter query names the directory the registry does, which also proves its struct layouts. */
    @Test
    void adaptersNameTheRegistrysCore() {
        HeadlessVulkan.assumeEnabled();
        assumeTrue(Platform.get() == Platform.WINDOWS, "the adapter query is Windows'");
        List<String> registry = NgxCore.registryCoreDirectories();
        assumeTrue(!registry.isEmpty(), "no NVIDIA driver");
        List<String> adapters = NgxCore.adapterCoreDirectories();
        System.out.println("registry " + registry + "\nadapters " + adapters);
        assertTrue(adapters.stream().anyMatch(registry.get(0)::equalsIgnoreCase), adapters + " lacks " + registry);
    }

    @Test
    void dlssUpscalesThePackImageToTheWindow(@TempDir Path data) {
        HeadlessVulkan.assumeEnabled();
        String folder = System.getProperty("chimera.dlss.dir", "");
        assumeTrue(!folder.isEmpty(), "DLSS runs with -Pchimera.dlss.dir=<folder holding nvngx_dlss.dll>");
        NgxCore core = NgxCore.load();
        assumeTrue(!Ngx.renderDocLayer(), "NGX fails under RenderDoc's Vulkan layer");
        Ngx.Setup setup = new Ngx.Setup("test", data, List.of(Path.of(folder)));
        List<String> instanceExtensions = Ngx.instanceExtensions(core, setup);
        List<String> deviceExtensions = new ArrayList<>();
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("ngx-probe",
                VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT, instanceExtensions, physical -> {
                    deviceExtensions.addAll(Ngx.deviceExtensions(core, physical, setup));
                    return deviceExtensions;
                });
                Ngx ngx = Ngx.init(core, gpu.device(), setup)) {
            System.out.println("NGX core " + core.path + ", parameter layout " + ngx.layout.name()
                    + "\n  instance extensions " + instanceExtensions + "\n  device extensions " + deviceExtensions
                    + "\n  " + ngx.support());
            assertTrue(ngx.support().available(), "DLSS unavailable: " + ngx.support());
            for (Ngx.Quality quality : Ngx.Quality.values()) {
                System.out.println("  " + quality + " " + ngx.renderSize(DISPLAY_WIDTH, DISPLAY_HEIGHT, quality));
            }
            Ngx.RenderSize size = ngx.renderSize(DISPLAY_WIDTH, DISPLAY_HEIGHT, Ngx.Quality.PERFORMANCE);
            int[][] centres = upscale(gpu, ngx, size.width(), size.height());
            System.out.println("  quadrant centres " + Arrays.deepToString(centres));
            for (int quadrant = 0; quadrant < QUADRANTS.length; quadrant++) {
                for (int channel = 0; channel < 3; channel++) {
                    assertEquals(QUADRANTS[quadrant][channel], centres[quadrant][channel], TOLERANCE,
                            "quadrant " + quadrant + " channel " + channel);
                }
            }
        }
    }

    /**
     * One DLSS frame as the game records it: an RGBA8 image with four flat quadrants, a depth-stencil depth read
     * through a depth view, and no motion, into an RGBA8 storage image at the display size. Returns the centre of
     * each output quadrant, which also proves the image keeps its orientation.
     */
    private static int[][] upscale(HeadlessVulkan.Device gpu, Ngx ngx, int width, int height) {
        try (MemoryStack stack = MemoryStack.stackPush();
                GpuImage colour = new GpuImage(gpu, VK_FORMAT_R8G8B8A8_UNORM, width, height,
                        VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, VK_IMAGE_ASPECT_COLOR_BIT,
                        VK_IMAGE_ASPECT_COLOR_BIT);
                GpuImage depth = new GpuImage(gpu, VK_FORMAT_D32_SFLOAT_S8_UINT, width, height,
                        VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT,
                        VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
                GpuImage motion = new GpuImage(gpu, VK_FORMAT_R16G16_SFLOAT, width, height,
                        VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, VK_IMAGE_ASPECT_COLOR_BIT,
                        VK_IMAGE_ASPECT_COLOR_BIT);
                GpuImage output = new GpuImage(gpu, VK_FORMAT_R8G8B8A8_UNORM, DISPLAY_WIDTH, DISPLAY_HEIGHT,
                        VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
                        VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
                HostBuffer upload = new HostBuffer(gpu, (long) width * height * 4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
                HostBuffer readback = new HostBuffer(gpu, (long) DISPLAY_WIDTH * DISPLAY_HEIGHT * 4,
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int[] rgb = QUADRANTS[(y < height / 2 ? 0 : 2) + (x < width / 2 ? 0 : 1)];
                    int pixel = (y * width + x) * 4;
                    for (int channel = 0; channel < 3; channel++) {
                        upload.mapped.put(pixel + channel, (byte) rgb[channel]);
                    }
                    upload.mapped.put(pixel + 3, (byte) 255);
                }
            }
            VkCommandBuffer command = begin(gpu);
            for (GpuImage input : List.of(colour, depth, motion)) {
                input.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            }
            vkCmdCopyBufferToImage(command, upload.buffer, colour.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    region(stack, width, height));
            vkCmdClearDepthStencilImage(command, depth.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VkClearDepthStencilValue.calloc(stack).depth(1.0f), depth.range(stack));
            vkCmdClearColorImage(command, motion.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VkClearColorValue.calloc(stack), motion.range(stack));
            for (GpuImage input : List.of(colour, depth, motion)) {
                input.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
            try (DlssFeature dlss = DlssFeature.create(ngx, command, width, height, DISPLAY_WIDTH, DISPLAY_HEIGHT,
                    Ngx.Quality.PERFORMANCE, DlssUpscale.FEATURE_FLAGS)) {
                gpu.submitAndWait(stack);
                command = begin(gpu);
                DlssUpscale.record(command, dlss, colour.ngx(), depth.ngx(), motion.ngx(), output.ngx(),
                        VK_IMAGE_LAYOUT_UNDEFINED);
                output.transition(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                vkCmdCopyImageToBuffer(command, output.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, readback.buffer,
                        region(stack, DISPLAY_WIDTH, DISPLAY_HEIGHT));
                gpu.submitAndWait(stack);
            }
            int[][] centres = new int[4][3];
            for (int quadrant = 0; quadrant < 4; quadrant++) {
                int x = DISPLAY_WIDTH / 4 + (quadrant % 2) * DISPLAY_WIDTH / 2;
                int y = DISPLAY_HEIGHT / 4 + (quadrant / 2) * DISPLAY_HEIGHT / 2;
                for (int channel = 0; channel < 3; channel++) {
                    centres[quadrant][channel] = readback.mapped.get((y * DISPLAY_WIDTH + x) * 4 + channel) & 0xFF;
                }
            }
            return centres;
        }
    }

    private static VkCommandBuffer begin(HeadlessVulkan.Device gpu) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ok(vkBeginCommandBuffer(gpu.command(), VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)));
        }
        return gpu.command();
    }

    private static VkBufferImageCopy.Buffer region(MemoryStack stack, int width, int height) {
        return VkBufferImageCopy.calloc(1, stack)
                .imageSubresource(layers -> layers.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1))
                .imageExtent(extent -> extent.set(width, height, 1));
    }

    /** A device-local image, with a view of {@code viewAspect}: the depth of a depth-stencil image, as the game. */
    private static final class GpuImage implements AutoCloseable {
        private final VkDevice device;
        private final int format;
        private final int width;
        private final int height;
        private final int aspect;
        private final int viewAspect;
        final long image;
        private final long memory;
        private final long view;

        GpuImage(HeadlessVulkan.Device gpu, int format, int width, int height, int usage, int aspect,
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

        VkImageSubresourceRange range(MemoryStack stack) {
            return VkImageSubresourceRange.calloc(stack).aspectMask(aspect).levelCount(1).layerCount(1);
        }

        void transition(MemoryStack stack, VkCommandBuffer command, int from, int to) {
            vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0,
                    null, null, VkImageMemoryBarrier.calloc(1, stack).sType$Default().oldLayout(from).newLayout(to)
                            .srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
                            .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT)
                            .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                            .image(image).subresourceRange(range(stack)));
        }

        DlssFeature.Image ngx() {
            return new DlssFeature.Image(view, image, format, width, height, viewAspect);
        }

        @Override
        public void close() {
            vkDestroyImageView(device, view, null);
            vkDestroyImage(device, image, null);
            vkFreeMemory(device, memory, null);
        }
    }

    /** A host-visible, mapped buffer to upload from or read back into. */
    private static final class HostBuffer implements AutoCloseable {
        private final VkDevice device;
        final long buffer;
        private final long memory;
        final ByteBuffer mapped;

        HostBuffer(HeadlessVulkan.Device gpu, long bytes, int usage) {
            this.device = gpu.device();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer handle = stack.mallocLong(1);
                ok(vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack).sType$Default().size(bytes).usage(usage)
                        .sharingMode(VK_SHARING_MODE_EXCLUSIVE), null, handle));
                buffer = handle.get(0);
                VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
                vkGetBufferMemoryRequirements(device, buffer, requirements);
                memory = gpu.allocate(stack, requirements,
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
