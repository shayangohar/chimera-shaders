// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

import net.chimera.config.ObjectMotion;

/**
 * The player's DLSS settings: sharpness in percent, the mip bias offset in quarter levels, whether DLSS changes
 * the pack's TAA settings, and whether the pack's effects after its TAA run at window size, off by default for
 * their cost.
 */
public record DlssSettings(boolean enabled, DlssMode mode, Ngx.Preset model, int sharpness,
                           ObjectMotion objectMotion, int mipBias, boolean packTaa, boolean fullResPost) {
    /** The mip bias offset's reach either way, in quarter levels. */
    public static final int MIP_BIAS_RANGE = 4;
    /** NVIDIA's defaults, off until picked. */
    public static final DlssSettings DEFAULT = new DlssSettings(false, DlssMode.AUTO, Ngx.Preset.AUTO, 0,
            ObjectMotion.ALL, 0, true, false);

    public DlssSettings {
        if (mode == null) mode = DlssMode.AUTO;
        if (model == null) model = Ngx.Preset.AUTO;
        if (objectMotion == null) objectMotion = ObjectMotion.ALL;
        sharpness = Math.clamp(sharpness, 0, 100);
        mipBias = Math.clamp(mipBias, -MIP_BIAS_RANGE, MIP_BIAS_RANGE);
    }

    /** The main page's settings, with the advanced page's at their defaults. */
    public DlssSettings(boolean enabled, DlssMode mode, Ngx.Preset model, int sharpness) {
        this(enabled, mode, model, sharpness, ObjectMotion.ALL, 0, true, false);
    }

    /** Whether the change needs new targets; a new model only remakes the DLSS instance, and sharpness nothing. */
    boolean rebuildsFrom(DlssSettings previous) {
        return previous == null || enabled != previous.enabled || mode != previous.mode
                || fullResPost != previous.fullResPost;
    }
}
