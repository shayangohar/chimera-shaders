// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

/**
 * How many launches more NVIDIA's Streamline starts for a player who leaves it on Auto: ten from the last one with DLSS
 * Frame Generation or Reflex on, or that downloaded its libraries. One number in the settings, of which -1 says that
 * the game last ran on a card Streamline is no use on, which isn't known until it has started.
 */
public record StreamlineUse(int launches) {
    private static final int MOST = 10;
    private static final int OTHER_CARD = -1;
    public static final StreamlineUse NONE = new StreamlineUse(0);
    /** As something of NVIDIA's is on, or its libraries have just arrived. */
    public static final StreamlineUse NOW = new StreamlineUse(MOST);

    /** A number that none of these rules would save counts for none. */
    public StreamlineUse {
        if (launches < OTHER_CARD || launches > MOST) launches = 0;
    }

    /**
     * Whether Streamline is to start with the game: for what is on in {@code saved}, or as the player keeps it ready.
     * AMD's Frame Generation comes before either while it is on, as Streamline would leave no room for it.
     */
    public boolean starts(FrameGenerationSettings saved, StreamlineStart ready) {
        if (launches == OTHER_CARD || saved.method() == FrameGenerationMethod.FSR) return false;
        return saved.usesStreamline() || ready == StreamlineStart.ON || ready == StreamlineStart.AUTO && launches > 0;
    }

    /**
     * After a start of {@code saved}, on an {@code nvidia} card or another, to go into the settings for the next.
     * Streamline that was {@code lost}, having started, isn't tried again just to be ready.
     */
    public StreamlineUse next(FrameGenerationSettings saved, StreamlineStart ready, boolean nvidia, boolean lost) {
        boolean on = saved.usesStreamline();
        // a player who never asked for it has nothing to hold back
        if (!nvidia) return on || launches != 0 || ready == StreamlineStart.ON ? new StreamlineUse(OTHER_CARD) : NONE;
        if (on) return NOW;
        // AMD's was picked over it, and is ready in every game without Streamline
        if (lost || saved.enabled()) return NONE;
        return launches > 0 ? new StreamlineUse(launches - 1) : NONE;
    }
}
