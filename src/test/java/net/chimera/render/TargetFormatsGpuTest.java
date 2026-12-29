// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.IrisColorFormats;
import net.chimera.shaderpack.PackDevice;
import net.chimera.testing.HeadlessVulkan;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_GRAPHICS_BIT;

/** What a pack keeps in signed normalized formats, on this GPU as it is and as if it refused them all. */
final class TargetFormatsGpuTest {
    private static final Set<Integer> SNORM = Set.of(10, 17, 38, 71, 78, 92);

    @Test
    void everySignedNormalizedTargetCanBeMade() {
        HeadlessVulkan.assumeEnabled();
        PackDevice usual = PackDevice.current();
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("chimera-target-formats", VK_QUEUE_GRAPHICS_BIT)) {
            PackDevice.set(ChimeraDevice.describe(gpu.physical(), List.of(), List.of()));
            System.out.println("[chimera] stand-ins for targets: " + PackDevice.current().targetStandIns());
            Map<Integer, Integer> all = IrisColorFormats.standIns(format -> !SNORM.contains(format)
                    && PackTargetImages.fits(gpu.physical(), format));
            assertEquals(SNORM, all.keySet());
            all.forEach((format, standIn) -> assertTrue(PackTargetImages.fits(gpu.physical(), standIn),
                    standIn + " for " + format));
            for (String token : IrisColorFormats.tokens()) {
                if (!token.contains("SNORM")) continue;
                IrisColorFormats.Format format = IrisColorFormats.target(token);
                assertTrue(PackTargetImages.fits(gpu.physical(), format.vkFormat()), token + " as " + format);
            }
        } finally {
            PackDevice.set(usual);
        }
    }
}
