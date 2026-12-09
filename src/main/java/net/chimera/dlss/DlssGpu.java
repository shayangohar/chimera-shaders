// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

/**
 * The GPU DLSS runs on. RTX 40 and newer run FP8, which presets M and L need to run fast; NVIDIA numbers its chips
 * by generation, and 0x2600 and up are Ada (RTX 40) and Blackwell (RTX 50).
 */
public record DlssGpu(String name, boolean fp8) {
    static final int NVIDIA = 0x10DE;

    static DlssGpu of(String name, int vendor, int device) {
        return new DlssGpu(name, vendor == NVIDIA && device >= 0x2600);
    }

    /** The model Auto picks: NVIDIA's for each mode with FP8, else K for every mode, since M and L run slowly. */
    public Ngx.Preset autoModel() {
        return fp8 ? Ngx.Preset.AUTO : Ngx.Preset.K;
    }
}
