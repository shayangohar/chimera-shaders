// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.framegen.Streamline;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.upscale.UpscaleBench;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;

import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.vulkan.KHRSurface.VK_KHR_SURFACE_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRWin32Surface.VK_KHR_WIN32_SURFACE_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;

/**
 * AMD's upscaler on the device NVIDIA's Streamline makes, which every start gives a player who keeps DLSS Frame
 * Generation ready. Needs {@code -Pchimera.gpu=true}, {@code -Pchimera.fsr.dir} and {@code -Pchimera.streamline.dir}.
 */
final class FsrBesideStreamlineTest {
    private static final String PROJECT_ID = "6d1d8a3e-5b0c-4f7e-9a42-c4e1d7b0f35a";

    @Test
    void fsrUpscalesOnStreamlinesDevice() {
        HeadlessVulkan.assumeEnabled();
        FsrTestDevice.sdk();
        String folder = System.getProperty("chimera.streamline.dir", "");
        assumeTrue(!folder.isEmpty(), "runs with -Pchimera.streamline.dir=<folder of Streamline's libraries>");
        assumeTrue(!"1".equals(System.getenv("ENABLE_VULKAN_RENDERDOC_CAPTURE")), "RenderDoc's layer is on");
        Streamline streamline = Streamline.load(Path.of(folder));
        streamline.init("test", PROJECT_ID, false, null);
        try (FsrTestDevice device = new FsrTestDevice("fsr-streamline",
                List.of(VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_WIN32_SURFACE_EXTENSION_NAME), physical -> {
                    assumeTrue(streamline.supported(Streamline.REFLEX, physical) == Streamline.OK, "no NVIDIA GPU");
                    List<String> extensions = new ArrayList<>(FsrTestDevice.extensions(physical));
                    extensions.add(VK_KHR_SWAPCHAIN_EXTENSION_NAME);
                    return extensions;
                }, through(streamline))) {
            // the first swapchain unloads the plugin while Frame Generation is off
            assertEquals(Streamline.OK, streamline.setLoaded(Streamline.FRAME_GENERATION, false));
            try (UpscaleBench bench = new UpscaleBench(device.gpu, VK_FORMAT_R8G8B8A8_UNORM,
                    () -> FsrContext.create(device.api, device.version, UpscaleBench.RENDER_WIDTH,
                            UpscaleBench.RENDER_HEIGHT, UpscaleBench.DISPLAY_WIDTH, UpscaleBench.DISPLAY_HEIGHT,
                            false))) {
                bench.assertJitterIsTheContentsShift(1.3);
            }
            streamline.close();
        }
    }

    private static HeadlessVulkan.Creation through(Streamline streamline) {
        return new HeadlessVulkan.Creation() {
            @Override
            public int createInstance(VkInstanceCreateInfo create, PointerBuffer out) {
                return streamline.createInstance(create.address(), memAddress(out));
            }

            @Override
            public int enumeratePhysicalDevices(VkInstance instance, IntBuffer count, PointerBuffer devices) {
                return streamline.enumeratePhysicalDevices(instance.address(), memAddress(count),
                        devices == null ? NULL : memAddress(devices));
            }

            @Override
            public int createDevice(VkPhysicalDevice physical, VkDeviceCreateInfo create, PointerBuffer out) {
                return streamline.createDevice(physical.address(), create.address(), memAddress(out));
            }
        };
    }
}
