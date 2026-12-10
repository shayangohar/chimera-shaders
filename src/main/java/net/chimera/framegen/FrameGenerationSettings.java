// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

/**
 * The player's Frame Generation settings: the frames shown for each one drawn, and Reflex's mode, which also runs
 * without Frame Generation.
 */
public record FrameGenerationSettings(boolean enabled, int multiplier, ReflexMode reflex) {
    /** One generated frame for each drawn one, NVIDIA's least; the driver says how many more a GPU makes. */
    public static final int MIN_MULTIPLIER = 2;
    /** Five generated frames, the most Streamline makes. */
    public static final int MAX_MULTIPLIER = 6;
    /** Off until picked. */
    public static final FrameGenerationSettings DEFAULT = new FrameGenerationSettings(false, MIN_MULTIPLIER,
            ReflexMode.OFF);

    public FrameGenerationSettings {
        if (reflex == null) reflex = ReflexMode.OFF;
        multiplier = Math.clamp(multiplier, MIN_MULTIPLIER, MAX_MULTIPLIER);
    }

    /** Reflex as it runs: the player's mode, and on at least with Frame Generation, which needs it. */
    public ReflexMode reflexInUse() {
        return enabled && reflex == ReflexMode.OFF ? ReflexMode.ON : reflex;
    }

    /** Whether either setting asks for NVIDIA's Streamline, which starts only with the game. */
    public boolean wantsStreamline() {
        return enabled || reflex != ReflexMode.OFF;
    }
}
