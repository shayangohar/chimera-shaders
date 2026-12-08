// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

/** The player's DLSS settings; sharpness in percent. */
public record DlssSettings(boolean enabled, DlssMode mode, Ngx.Preset model, int sharpness) {
    /** NVIDIA's defaults, off until picked. */
    public static final DlssSettings DEFAULT = new DlssSettings(false, DlssMode.AUTO, Ngx.Preset.AUTO, 0);

    public DlssSettings {
        if (mode == null) mode = DlssMode.AUTO;
        if (model == null) model = Ngx.Preset.AUTO;
        sharpness = Math.clamp(sharpness, 0, 100);
    }

    /** Whether the change needs new targets and a new DLSS instance; sharpness doesn't. */
    boolean rebuildsFrom(DlssSettings previous) {
        return previous == null || enabled != previous.enabled || mode != previous.mode || model != previous.model;
    }
}
