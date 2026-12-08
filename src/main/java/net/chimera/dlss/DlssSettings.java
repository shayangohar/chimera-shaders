// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

/** The player's DLSS settings, saved in chimera.properties: whether DLSS runs, its mode and its model. */
public record DlssSettings(boolean enabled, Ngx.Quality mode, Ngx.Preset model) {
    /** Off until the player turns it on, then Quality with NVIDIA's model. */
    public static final DlssSettings DEFAULT = new DlssSettings(false, Ngx.Quality.QUALITY, Ngx.Preset.AUTO);

    public DlssSettings {
        if (mode == null) mode = DEFAULT.mode;
        if (model == null) model = DEFAULT.model;
    }

    public DlssSettings withEnabled(boolean on) {
        return new DlssSettings(on, mode, model);
    }

    public DlssSettings withMode(Ngx.Quality next) {
        return new DlssSettings(enabled, next, model);
    }

    public DlssSettings withModel(Ngx.Preset next) {
        return new DlssSettings(enabled, mode, next);
    }
}
