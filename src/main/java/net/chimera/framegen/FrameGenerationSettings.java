// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.fsr.FsrVersion;

/**
 * The player's Frame Generation settings: whose it is, DLSS's multiplier and FSR's version. Reflex's mode also runs
 * alone, and waits unused while AMD's generates.
 */
public record FrameGenerationSettings(FrameGenerationMethod method, int multiplier, FsrVersion fsrVersion,
                                      ReflexMode reflex) {
    /** One generated frame for each drawn one, NVIDIA's least; the driver says how many more a GPU makes. */
    public static final int MIN_MULTIPLIER = 2;
    /** Five generated frames, the most Streamline makes. */
    public static final int MAX_MULTIPLIER = 6;
    public static final FrameGenerationSettings DEFAULT = new FrameGenerationSettings(FrameGenerationMethod.OFF,
            MIN_MULTIPLIER, FsrVersion.AUTO, ReflexMode.OFF);

    public FrameGenerationSettings {
        if (method == null) method = FrameGenerationMethod.OFF;
        if (fsrVersion == null) fsrVersion = FsrVersion.AUTO;
        if (reflex == null) reflex = ReflexMode.OFF;
        multiplier = Math.clamp(multiplier, MIN_MULTIPLIER, MAX_MULTIPLIER);
    }

    /** NVIDIA's settings, with DLSS Frame Generation on or off. */
    public FrameGenerationSettings(boolean dlss, int multiplier, ReflexMode reflex) {
        this(dlss ? FrameGenerationMethod.DLSS : FrameGenerationMethod.OFF, multiplier, FsrVersion.AUTO, reflex);
    }

    public boolean enabled() {
        return method != FrameGenerationMethod.OFF;
    }

    /** The frames to generate for each drawn one; AMD's library makes one. */
    int generated() {
        return method == FrameGenerationMethod.FSR ? 1 : multiplier - 1;
    }

    /** Reflex as it runs: the player's mode, and on at least with DLSS Frame Generation, which needs it. */
    ReflexMode reflexInUse() {
        return method == FrameGenerationMethod.DLSS && reflex == ReflexMode.OFF ? ReflexMode.ON : reflex;
    }

    /** Whether either setting asks for NVIDIA's Streamline, which starts only with the game and never beside AMD's. */
    public boolean wantsStreamline() {
        return method == FrameGenerationMethod.DLSS || method == FrameGenerationMethod.OFF && reflex != ReflexMode.OFF;
    }
}
