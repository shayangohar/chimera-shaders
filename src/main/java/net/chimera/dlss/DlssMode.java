// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

/** The DLSS mode a player picks: one of NGX's, or Auto, which picks by the screen's height. */
public enum DlssMode {
    AUTO(null),
    DLAA(Ngx.Quality.DLAA),
    QUALITY(Ngx.Quality.QUALITY),
    BALANCED(Ngx.Quality.BALANCED),
    PERFORMANCE(Ngx.Quality.PERFORMANCE),
    ULTRA_PERFORMANCE(Ngx.Quality.ULTRA_PERFORMANCE);

    private final Ngx.Quality quality;

    DlssMode(Ngx.Quality quality) {
        this.quality = quality;
    }

    /** NGX's mode for an {@code outputHeight} screen; Auto takes Quality to 1440p, Performance to 5K, then Ultra. */
    public Ngx.Quality quality(int outputHeight) {
        if (quality != null) return quality;
        if (outputHeight <= 1600) return Ngx.Quality.QUALITY;
        return outputHeight <= 2880 ? Ngx.Quality.PERFORMANCE : Ngx.Quality.ULTRA_PERFORMANCE;
    }
}
