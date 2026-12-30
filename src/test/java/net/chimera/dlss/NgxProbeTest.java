// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import net.chimera.upscale.UpscaleFrame;
import net.chimera.upscale.UpscalePass;
import net.chimera.upscale.UpscaleQuality;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkPhysicalDevice;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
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

    /** The query that greys out DLSS on other GPUs, read before NGX starts; this machine runs DLSS. */
    @Test
    void ngxSaysThisGpuRunsDlss(@TempDir Path data) {
        try (NgxTestDevice device = new NgxTestDevice("ngx requirements", data)) {
            Ngx.Requirement requirement = device.requirement;
            assertTrue(NgxCore.succeeded(requirement.result()), "result " + requirement.result());
            assertEquals(0, requirement.unsupported(), "support bits");
            assertTrue(requirement.minArchitecture() > 0, "a minimum architecture: " + requirement);
        }
    }

    /** The game names NGX's extensions without asking it, so an SDK or driver that wants others has to show here. */
    @Test
    void theKnownExtensionsAreAllNgxWants(@TempDir Path data) {
        try (NgxTestDevice device = new NgxTestDevice("ngx extensions", data)) {
            assertEquals(Set.copyOf(device.instanceExtensions), Set.copyOf(NgxExtensions.INSTANCE));
            assertEquals(Set.copyOf(device.deviceExtensions), Set.copyOf(NgxExtensions.DEVICE));
        }
    }

    /** NGX, asked for its extensions once it runs, has started by then on a device that may lack one of them. */
    @Test
    void ngxStartsWithoutItsExtensionsAndSaysWhatItWants(@TempDir Path data) {
        HeadlessVulkan.assumeEnabled();
        String folder = System.getProperty("chimera.dlss.dir", "");
        assumeTrue(!folder.isEmpty(), "DLSS runs with -Pchimera.dlss.dir=<folder holding nvngx_dlss.dll>");
        assumeTrue(!Ngx.renderDocLayer(), "NGX fails under RenderDoc's Vulkan layer");
        NgxCore core = NgxCore.load();
        Ngx.Setup setup = new Ngx.Setup("test", data, List.of(Path.of(folder)));
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("ngx bare", VK_QUEUE_GRAPHICS_BIT);
             Ngx ngx = Ngx.init(core, gpu.device(), setup)) {
            assertFalse(ngx.support().available());
            VkPhysicalDevice physical = gpu.device().getPhysicalDevice();
            assertEquals(0, Ngx.unsupported(core, physical, setup), "the card, driver and system would do");
            assertEquals(NgxExtensions.DEVICE.size(),
                    NgxExtensions.lacking(Ngx.deviceExtensions(core, physical, setup), Set.of()).size());
        }
    }

    @Test
    void dlssUpscalesThePackImageToTheWindow(@TempDir Path data) {
        try (NgxTestDevice device = new NgxTestDevice("ngx-probe", data)) {
            Ngx ngx = device.ngx;
            System.out.println("NGX core " + device.core.path + ", parameter layout " + ngx.layout.name()
                    + "\n  instance extensions " + device.instanceExtensions
                    + "\n  device extensions " + device.deviceExtensions + "\n  " + ngx.support());
            assertTrue(ngx.support().available(), "DLSS unavailable: " + ngx.support());
            for (UpscaleQuality quality : UpscaleQuality.values()) {
                System.out.println("  " + quality + " " + ngx.renderSize(DISPLAY_WIDTH, DISPLAY_HEIGHT, quality));
            }
            Ngx.RenderSize size = ngx.renderSize(DISPLAY_WIDTH, DISPLAY_HEIGHT, UpscaleQuality.PERFORMANCE);
            int[][] centres = upscale(device.gpu, ngx, size.width(), size.height());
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
     * One DLSS frame as the game records it, from four flat RGBA8 quadrants, a depth view of a depth-stencil image
     * and no motion. Returns each output quadrant's centre, which also proves the orientation.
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
            VkCommandBuffer command = gpu.begin();
            for (GpuImage input : List.of(colour, depth, motion)) {
                input.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            }
            vkCmdCopyBufferToImage(command, upload.buffer, colour.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    colour.region(stack));
            vkCmdClearDepthStencilImage(command, depth.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VkClearDepthStencilValue.calloc(stack).depth(1.0f), depth.range(stack));
            vkCmdClearColorImage(command, motion.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VkClearColorValue.calloc(stack), motion.range(stack));
            for (GpuImage input : List.of(colour, depth, motion)) {
                input.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
            try (DlssFeature dlss = DlssFeature.create(ngx, command, width, height, DISPLAY_WIDTH, DISPLAY_HEIGHT,
                    UpscaleQuality.PERFORMANCE, Ngx.Preset.K, DlssFeature.DISPLAY_READY)) {
                gpu.submitAndWait(stack);
                command = gpu.begin();
                UpscalePass.record(command, dlss, new UpscaleFrame(ngx(colour), ngx(depth), ngx(motion),
                        ngx(output), 0, 0, 1, 1, true, 0, null), VK_IMAGE_LAYOUT_UNDEFINED);
                output.transition(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                vkCmdCopyImageToBuffer(command, output.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, readback.buffer,
                        output.region(stack));
                HostBuffer.hostReads(stack, command);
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

    private static UpscaleFrame.Image ngx(GpuImage image) {
        return NgxTestDevice.image(image);
    }
}
