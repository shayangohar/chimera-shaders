// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

/** The DLSS mode a player picks, in the order NVIDIA's RTX UI guidelines give: Auto, then NGX's, DLAA last. */
public enum DlssMode {
    AUTO(null),
    QUALITY(Ngx.Quality.QUALITY),
    BALANCED(Ngx.Quality.BALANCED),
    PERFORMANCE(Ngx.Quality.PERFORMANCE),
    ULTRA_PERFORMANCE(Ngx.Quality.ULTRA_PERFORMANCE),
    DLAA(Ngx.Quality.DLAA);

    private final Ngx.Quality quality;

    DlssMode(Ngx.Quality quality) {
        this.quality = quality;
    }

    /** NGX's mode for a {@code width} x {@code height} screen; Auto follows NVIDIA's table by pixel count. */
    public Ngx.Quality quality(int width, int height) {
        if (quality != null) return quality;
        long pixels = (long) width * height;
        // NVIDIA's table turns DLSS off below 1080p; DLAA keeps it on, so a resize never reloads the pack
        if (pixels < 1920L * 1080) return Ngx.Quality.DLAA;
        if (pixels <= 2560L * 1440) return Ngx.Quality.QUALITY;
        if (pixels <= 3840L * 2160) return Ngx.Quality.PERFORMANCE;
        return Ngx.Quality.ULTRA_PERFORMANCE;
    }
}
