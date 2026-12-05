// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.testing.HeadlessVulkan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static net.chimera.testing.HeadlessVulkan.ok;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.vulkan.VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_COMPUTE_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK10.vkBeginCommandBuffer;

/** NGX and DLSS on a headless device: the core's signatures, struct layouts and vtable slots, on a real GPU. */
class NgxProbeTest {
    private static final int DISPLAY_WIDTH = 2560;
    private static final int DISPLAY_HEIGHT = 1440;

    @Test
    void dlssUpscalesAFlatImage(@TempDir Path data) {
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
            float[] centre = DlssSelfTest.run(ngx, commands(gpu), DISPLAY_WIDTH, DISPLAY_HEIGHT,
                    Ngx.Quality.PERFORMANCE);
            System.out.printf("  output centre %.4f %.4f %.4f %.4f%n", centre[0], centre[1], centre[2], centre[3]);
            for (int channel = 0; channel < 3; channel++) {
                assertEquals(DlssSelfTest.COLOUR[channel], centre[channel], 0.02, "channel " + channel);
            }
        }
    }

    private static DlssSelfTest.Commands commands(HeadlessVulkan.Device gpu) {
        return new DlssSelfTest.Commands() {
            @Override
            public VkCommandBuffer begin() {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    ok(vkBeginCommandBuffer(gpu.command(), VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                            .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)));
                }
                return gpu.command();
            }

            @Override
            public void submitAndWait() {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    gpu.submitAndWait(stack);
                }
            }
        };
    }
}
