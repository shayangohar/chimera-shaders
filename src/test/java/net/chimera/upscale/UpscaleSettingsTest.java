// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.upscale;

import net.chimera.config.ObjectMotion;
import net.chimera.config.Upscaling;
import net.chimera.dlss.Ngx;
import net.chimera.fsr.FsrVersion;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The player's upscaling settings: the mode Auto picks, and which changes rebuild the targets. */
final class UpscaleSettingsTest {
    /** NVIDIA's RTX UI guidelines by output pixels, with DLAA where they turn DLSS off; a picked mode stays. */
    @Test
    void autoModeFollowsNvidiasTable() {
        assertEquals(UpscaleQuality.DLAA, UpscaleMode.AUTO.quality(1600, 900), "below 1080p");
        assertEquals(UpscaleQuality.QUALITY, UpscaleMode.AUTO.quality(1920, 1080));
        assertEquals(UpscaleQuality.QUALITY, UpscaleMode.AUTO.quality(2560, 1440));
        assertEquals(UpscaleQuality.PERFORMANCE, UpscaleMode.AUTO.quality(3440, 1440), "ultrawide 1440p");
        assertEquals(UpscaleQuality.PERFORMANCE, UpscaleMode.AUTO.quality(3840, 2160));
        assertEquals(UpscaleQuality.ULTRA_PERFORMANCE, UpscaleMode.AUTO.quality(5120, 2880));
        assertEquals(UpscaleQuality.ULTRA_PERFORMANCE, UpscaleMode.AUTO.quality(7680, 4320));
        assertEquals(UpscaleQuality.DLAA, UpscaleMode.DLAA.quality(7680, 4320));
        assertEquals(UpscaleQuality.BALANCED, UpscaleMode.BALANCED.quality(1280, 720));
    }

    /** Off, Auto, Quality, Balanced, Performance, Ultra Performance, DLAA in NVIDIA's guidelines. */
    @Test
    void modesComeInNvidiasOrder() {
        assertEquals(List.of(UpscaleMode.AUTO, UpscaleMode.QUALITY, UpscaleMode.BALANCED, UpscaleMode.PERFORMANCE,
                UpscaleMode.ULTRA_PERFORMANCE, UpscaleMode.DLAA), List.of(UpscaleMode.values()));
    }

    /** Sharpening is read each frame; only what the instance or the render size depends on rebuilds them. */
    @Test
    void onlyWhatTheUpscalerRunsOnRebuildsIt() {
        UpscaleSettings quality = settings(Upscaling.DLSS, UpscaleMode.QUALITY, Ngx.Preset.AUTO, 0);
        assertFalse(settings(Upscaling.DLSS, UpscaleMode.QUALITY, Ngx.Preset.AUTO, 40).rebuildsFrom(quality),
                "sharper");
        assertTrue(settings(Upscaling.OFF, UpscaleMode.QUALITY, Ngx.Preset.AUTO, 0).rebuildsFrom(quality), "off");
        assertTrue(settings(Upscaling.DLSS, UpscaleMode.DLAA, Ngx.Preset.AUTO, 0).rebuildsFrom(quality), "mode");
        assertTrue(new UpscaleSettings(Upscaling.DLSS, UpscaleMode.QUALITY, Ngx.Preset.AUTO, FsrVersion.AUTO, 0,
                ObjectMotion.ALL, 0, true, true).rebuildsFrom(quality), "post effects move to window size");
        assertFalse(settings(Upscaling.DLSS, UpscaleMode.QUALITY, Ngx.Preset.K, 0).rebuildsFrom(quality),
                "a model only remakes the instance");
        assertFalse(new UpscaleSettings(Upscaling.DLSS, UpscaleMode.QUALITY, Ngx.Preset.AUTO, FsrVersion.FSR3, 0,
                ObjectMotion.ALL, 0, true, false).rebuildsFrom(quality), "as a version does");
        assertEquals(100, settings(Upscaling.DLSS, UpscaleMode.QUALITY, Ngx.Preset.AUTO, 300).sharpness(), "held");
    }

    private static UpscaleSettings settings(Upscaling method, UpscaleMode mode, Ngx.Preset model, int sharpness) {
        return new UpscaleSettings(method, mode, model, sharpness);
    }
}
