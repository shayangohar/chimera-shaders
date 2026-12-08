// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

/**
 * The player's DLSS settings: whether DLSS is the upscaling method, its mode, its model, and the sharpening after
 * it in percent.
 */
public record DlssSettings(boolean enabled, DlssMode mode, Ngx.Preset model, int sharpness) {
    /** Off until the player picks DLSS, then Auto for both and no sharpening, as NVIDIA's guidelines default. */
    public static final DlssSettings DEFAULT = new DlssSettings(false, DlssMode.AUTO, Ngx.Preset.AUTO, 0);

    public DlssSettings {
        if (mode == null) mode = DlssMode.AUTO;
        if (model == null) model = Ngx.Preset.AUTO;
        sharpness = Math.clamp(sharpness, 0, 100);
    }

    /** Whether DLSS runs differently, so the targets and its instance are rebuilt; sharpening needs neither. */
    boolean rebuildsFrom(DlssSettings previous) {
        return previous == null || enabled != previous.enabled || mode != previous.mode || model != previous.model;
    }
}
