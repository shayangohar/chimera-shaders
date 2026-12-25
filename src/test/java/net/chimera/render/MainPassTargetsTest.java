// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.config.Upscaling;
import net.chimera.upscale.Upscale;
import net.chimera.upscale.UpscaleQuality;
import org.junit.jupiter.api.Test;

import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;

/** When a recreated swapchain keeps the main pass's resources, and with them the pack's history. */
final class MainPassTargetsTest {
    private static final int FORMAT = VK_FORMAT_B8G8R8A8_UNORM;
    private static final BiFunction<Integer, Integer, Upscale> NO_DLSS = (width, height) -> null;
    private static final Upscale QUALITY = new Upscale(Upscaling.DLSS, UpscaleQuality.QUALITY, 1707, 907);

    /** A minimized window recreates the swapchain at 0x0; Minecraft and Iris ignore that size. */
    @Test
    void aMinimizedWindowKeepsTheResources() {
        assertTrue(MainPassTargets.serves(2560, 1361, FORMAT, null, 0, 0, FORMAT, NO_DLSS));
    }

    /** The restore recreates it at the old size, which is no resize for Iris either. */
    @Test
    void aRestoreAtTheBuiltSizeKeepsTheResources() {
        assertTrue(MainPassTargets.serves(2560, 1361, FORMAT, null, 2560, 1361, FORMAT, NO_DLSS));
    }

    @Test
    void aNewSizeRebuildsTheResources() {
        assertFalse(MainPassTargets.serves(2560, 1361, FORMAT, null, 1280, 720, FORMAT, NO_DLSS));
        assertFalse(MainPassTargets.serves(2560, 1361, FORMAT, null, 2560, 1440, FORMAT, NO_DLSS));
    }

    /** Resources built while minimized are 1x1, so the restore rebuilds them at full size. */
    @Test
    void resourcesBuiltWhileMinimizedAreRebuiltOnRestore() {
        assertFalse(MainPassTargets.serves(1, 1, FORMAT, null, 2560, 1361, FORMAT, NO_DLSS));
    }

    /** The present render pass is built for the swapchain's format. */
    @Test
    void aNewPresentFormatRebuildsTheResources() {
        assertFalse(MainPassTargets.serves(2560, 1361, FORMAT, null, 2560, 1361, VK_FORMAT_R8G8B8A8_UNORM,
                NO_DLSS));
    }

    /** DLSS turning on or off resizes the pack, so the next swapchain update rebuilds the targets. */
    @Test
    void aChangedUpscaleRebuildsTheResources() {
        assertTrue(MainPassTargets.serves(2560, 1361, FORMAT, QUALITY, 2560, 1361, FORMAT,
                (width, height) -> QUALITY));
        assertFalse(MainPassTargets.serves(2560, 1361, FORMAT, QUALITY, 2560, 1361, FORMAT, NO_DLSS));
        assertFalse(MainPassTargets.serves(2560, 1361, FORMAT, null, 2560, 1361, FORMAT,
                (width, height) -> QUALITY));
    }

    /** Where the effects after the pack's TAA run depends on the method, even at the same render size. */
    @Test
    void anotherMethodRebuildsTheResources() {
        Upscale fsr = new Upscale(Upscaling.FSR, QUALITY.quality(), QUALITY.width(), QUALITY.height());
        assertFalse(MainPassTargets.serves(2560, 1361, FORMAT, QUALITY, 2560, 1361, FORMAT, (width, height) -> fsr));
    }

    /** Minimised, DLSS is never asked: it refuses tiny outputs, and the targets wait for the restore. */
    @Test
    void aMinimizedWindowKeepsTheUpscale() {
        assertTrue(MainPassTargets.serves(2560, 1361, FORMAT, QUALITY, 0, 0, FORMAT,
                (width, height) -> fail("asked DLSS for a 0x0 window")));
    }
}
