// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.upscale.UpscaleBench;
import net.chimera.upscale.UpscaleQuality;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryStack;

import java.nio.file.Path;

import static net.chimera.upscale.UpscaleBench.DISPLAY_HEIGHT;
import static net.chimera.upscale.UpscaleBench.DISPLAY_WIDTH;
import static net.chimera.upscale.UpscaleBench.RENDER_HEIGHT;
import static net.chimera.upscale.UpscaleBench.RENDER_WIDTH;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;

/** Which way DLSS reads the jitter and motion vectors Chimera passes. */
final class DlssConventionTest {
    @Test
    void jitterIsTheContentsShift(@TempDir Path data) {
        try (NgxTestDevice device = new NgxTestDevice("dlss-jitter", data); UpscaleBench bench = bench(device)) {
            bench.assertJitterIsTheContentsShift(1.5);
        }
    }

    @Test
    void motionPointsToLastFrame(@TempDir Path data) {
        try (NgxTestDevice device = new NgxTestDevice("dlss-motion", data); UpscaleBench bench = bench(device)) {
            bench.assertMotionPointsToLastFrame(1.5);
        }
    }

    @Test
    void aJoinedDepthReadsAsTheWorlds(@TempDir Path data) {
        try (NgxTestDevice device = new NgxTestDevice("dlss-depth", data); UpscaleBench bench = bench(device)) {
            bench.assertJoinedDepthReadsAsTheWorlds();
        }
    }

    private static UpscaleBench bench(NgxTestDevice device) {
        Ngx.RenderSize size = device.ngx.renderSize(DISPLAY_WIDTH, DISPLAY_HEIGHT, UpscaleQuality.PERFORMANCE);
        assertEquals(RENDER_WIDTH, size.width());
        assertEquals(RENDER_HEIGHT, size.height());
        return new UpscaleBench(device.gpu, VK_FORMAT_R8G8B8A8_UNORM, () -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                DlssFeature feature = DlssFeature.create(device.ngx, device.gpu.begin(), RENDER_WIDTH, RENDER_HEIGHT,
                        DISPLAY_WIDTH, DISPLAY_HEIGHT, UpscaleQuality.PERFORMANCE, Ngx.Preset.AUTO,
                        DlssFeature.DISPLAY_READY);
                device.gpu.submitAndWait(stack);
                return feature;
            }
        });
    }
}
