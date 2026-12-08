// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

/** The player's DLSS settings: whether DLSS is the upscaling method, its mode and its model. */
public record DlssSettings(boolean enabled, DlssMode mode, Ngx.Preset model) {
    /** Off until the player picks DLSS, then Auto for both. */
    public static final DlssSettings DEFAULT = new DlssSettings(false, DlssMode.AUTO, Ngx.Preset.AUTO);

    public DlssSettings {
        if (mode == null) mode = DlssMode.AUTO;
        if (model == null) model = Ngx.Preset.AUTO;
    }
}
