// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.upscale;

/** The upscaling mode a player picks, in NVIDIA's UI order. */
public enum UpscaleMode {
    AUTO(null),
    QUALITY(UpscaleQuality.QUALITY),
    BALANCED(UpscaleQuality.BALANCED),
    PERFORMANCE(UpscaleQuality.PERFORMANCE),
    ULTRA_PERFORMANCE(UpscaleQuality.ULTRA_PERFORMANCE),
    DLAA(UpscaleQuality.DLAA);

    private final UpscaleQuality quality;

    UpscaleMode(UpscaleQuality quality) {
        this.quality = quality;
    }

    /** The quality for a {@code width} x {@code height} screen; Auto follows NVIDIA's table by pixel count. */
    public UpscaleQuality quality(int width, int height) {
        if (quality != null) return quality;
        long pixels = (long) width * height;
        // NVIDIA's table turns DLSS off below 1080p; DLAA keeps it on, so a resize never reloads the pack
        if (pixels < 1920L * 1080) return UpscaleQuality.DLAA;
        if (pixels <= 2560L * 1440) return UpscaleQuality.QUALITY;
        if (pixels <= 3840L * 2160) return UpscaleQuality.PERFORMANCE;
        return UpscaleQuality.ULTRA_PERFORMANCE;
    }
}
