// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.upscale;

import net.chimera.config.ObjectMotion;
import net.chimera.config.Upscaling;
import net.chimera.dlss.Ngx;
import net.chimera.fsr.FsrVersion;

/**
 * The player's upscaling settings: DLSS's model, FSR's version, sharpness in percent, the mip bias offset in quarter
 * levels, whether the pack's TAA settings change for the upscaler, and whether the pack's effects after its TAA run at
 * window size, off by default for their cost.
 */
public record UpscaleSettings(Upscaling method, UpscaleMode mode, Ngx.Preset model, FsrVersion fsrVersion,
                              int sharpness, ObjectMotion objectMotion, int mipBias, boolean packTaa,
                              boolean fullResPost) {
    /** The mip bias offset's reach either way, in quarter levels. */
    public static final int MIP_BIAS_RANGE = 4;
    /** NVIDIA's defaults, off until picked. */
    public static final UpscaleSettings DEFAULT = new UpscaleSettings(Upscaling.OFF, UpscaleMode.AUTO,
            Ngx.Preset.AUTO, FsrVersion.AUTO, 0, ObjectMotion.ALL, 0, true, false);

    public UpscaleSettings {
        if (method == null) method = Upscaling.OFF;
        if (mode == null) mode = UpscaleMode.AUTO;
        if (model == null) model = Ngx.Preset.AUTO;
        if (fsrVersion == null) fsrVersion = FsrVersion.AUTO;
        if (objectMotion == null) objectMotion = ObjectMotion.ALL;
        sharpness = Math.clamp(sharpness, 0, 100);
        mipBias = Math.clamp(mipBias, -MIP_BIAS_RANGE, MIP_BIAS_RANGE);
    }

    /** The main page's settings, with the advanced page's at their defaults. */
    public UpscaleSettings(Upscaling method, UpscaleMode mode, Ngx.Preset model, int sharpness) {
        this(method, mode, model, FsrVersion.AUTO, sharpness, ObjectMotion.ALL, 0, true, false);
    }

    /** Whether the change needs new targets; a model or version only remakes the instance, and sharpness nothing. */
    boolean rebuildsFrom(UpscaleSettings previous) {
        return method != previous.method || mode != previous.mode || fullResPost != previous.fullResPost;
    }
}
