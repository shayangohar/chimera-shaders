// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.upscale.UpscaleFrame;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_COMPUTE_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_GRAPHICS_BIT;

/**
 * A headless device with NGX up on it, for a test that runs with {@code -Pchimera.gpu=true} and
 * {@code -Pchimera.dlss.dir=<folder holding nvngx_dlss.dll>}; skips the test otherwise.
 */
final class NgxTestDevice implements AutoCloseable {
    final NgxCore core;
    final List<String> instanceExtensions;
    final List<String> deviceExtensions = new ArrayList<>();
    /** What NGX said about DLSS on the chosen GPU before its init. */
    Ngx.Requirement requirement;
    final HeadlessVulkan.Device gpu;
    final Ngx ngx;

    /** NGX writes its logs under {@code data}. */
    NgxTestDevice(String name, Path data) {
        HeadlessVulkan.assumeEnabled();
        String folder = System.getProperty("chimera.dlss.dir", "");
        assumeTrue(!folder.isEmpty(), "DLSS runs with -Pchimera.dlss.dir=<folder holding nvngx_dlss.dll>");
        core = NgxCore.load();
        assumeTrue(!Ngx.renderDocLayer(), "NGX fails under RenderDoc's Vulkan layer");
        Ngx.Setup setup = new Ngx.Setup("test", data, List.of(Path.of(folder)));
        instanceExtensions = Ngx.instanceExtensions(core, setup);
        gpu = new HeadlessVulkan.Device(name, VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT, instanceExtensions,
                physical -> {
                    requirement = Ngx.requirement(core, physical, setup);
                    deviceExtensions.addAll(Ngx.deviceExtensions(core, physical, setup));
                    return deviceExtensions;
                });
        Ngx started = null;
        try {
            started = Ngx.init(core, gpu.device(), setup);
            assertTrue(started.support().available(), "DLSS unavailable: " + started.support());
        } catch (RuntimeException | Error failure) {
            if (started != null) started.close();
            gpu.close();
            throw failure;
        }
        ngx = started;
    }

    /** {@code image} as DLSS takes it. */
    static UpscaleFrame.Image image(GpuImage image) {
        return new UpscaleFrame.Image(image.view, image.image, image.format, image.width, image.height,
                image.viewAspect);
    }

    @Override
    public void close() {
        try {
            ngx.close();
        } finally {
            gpu.close();
        }
    }
}
