// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dlss;

/** The GPU DLSS runs on; FP8 (RTX 40 and newer, chip IDs from 0x2600) runs presets M and L fast. */
public record DlssGpu(String name, boolean fp8) {
    static final int NVIDIA = 0x10DE;

    static DlssGpu of(String name, int vendor, int device) {
        return new DlssGpu(name, vendor == NVIDIA && device >= 0x2600);
    }

    /** Auto's model: NVIDIA's per mode with FP8, else K. */
    public Ngx.Preset autoModel() {
        return fp8 ? Ngx.Preset.AUTO : Ngx.Preset.K;
    }
}
