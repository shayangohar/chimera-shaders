// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FramePacingTest {
    @Test
    void reportsPercentilesWaitsAndSources() {
        FramePacing pacing = new FramePacing();
        for (int ms = 1; ms <= 100; ms++) pacing.addInterval(ms * 1_000_000L);
        pacing.addWaits(5_000_000, 2_000_000, 0);
        pacing.addWaits(0, 4_000_000, 1_000_000);
        pacing.addFenceSource("TransferQueue.copyBufferCmd");
        pacing.addFenceSource("VulkanImage.uploadSubTextureAsync");
        pacing.addFenceSource("VulkanImage.uploadSubTextureAsync");
        pacing.addChunks(5, 3, 1 << 20);
        pacing.addChunks(0, 2, 1 << 19);
        String report = pacing.report();
        assertTrue(report.contains("median 51.0 ms, 99th 100.0 ms, worst 100.0 ms; 1% low 10 FPS"), report);
        assertTrue(report.contains("upload fences 2.50 ms (50% of frames), earlier frame 3.00 ms, present 0.50 ms"),
                report);
        assertTrue(report.contains("from: VulkanImage.uploadSubTextureAsync 2, TransferQueue.copyBufferCmd 1"), report);
        assertTrue(report.contains("chunk sections: 5 built, 5 uploaded (1.5 MB)"), report);
        pacing.reset();
        assertEquals("", pacing.report());
    }
}
