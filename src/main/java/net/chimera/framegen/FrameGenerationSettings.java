// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

/** The player's Frame Generation settings: the frames shown for each one drawn, and Reflex's mode. */
public record FrameGenerationSettings(boolean enabled, int multiplier, ReflexMode reflex) {
    /** One generated frame for each drawn one, NVIDIA's least; the driver says how many more a GPU makes. */
    public static final int MIN_MULTIPLIER = 2;
    /** Five generated frames, the most Streamline makes. */
    public static final int MAX_MULTIPLIER = 6;
    /** Off until picked. */
    public static final FrameGenerationSettings DEFAULT = new FrameGenerationSettings(false, MIN_MULTIPLIER,
            ReflexMode.ON);

    public FrameGenerationSettings {
        if (reflex == null) reflex = ReflexMode.ON;
        multiplier = Math.clamp(multiplier, MIN_MULTIPLIER, MAX_MULTIPLIER);
    }

    /** Reflex as it runs: on with Frame Generation, which needs it, and off without. */
    ReflexMode reflexInUse() {
        if (!enabled) return ReflexMode.OFF;
        return reflex == ReflexMode.OFF ? ReflexMode.ON : reflex;
    }
}
