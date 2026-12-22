// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.config.ChimeraConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * How long frames may wait for the programs of Create's parts. While a world or a pack loads they wait, up to
 * {@link #LIMIT_NANOS} in all, so the parts are there from the start; in play a part shows once its program is
 * ready. Render thread only.
 */
public final class LoadWait {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final long LIMIT_NANOS = 5_000_000_000L;
    /** How many frames after a load still belong to it: a world's parts can take a few to arrive. */
    static final int FRAMES = 60;
    private static final LoadWait GAME = new LoadWait();

    private int frames;
    private long waited;
    private boolean loading;

    LoadWait() {}

    /** A pack has loaded, with none of its parts' programs built. */
    static void packLoaded() {
        GAME.begin();
    }

    /** Counts a frame of the level, parts or not; {@code loadingScreen} while the game shows one over it. */
    public static void frame(boolean loadingScreen) {
        GAME.count(loadingScreen);
    }

    /** How many nanoseconds a draw may still wait; 0 in play, or with the option off. */
    public static long left() {
        long left = GAME.remaining();
        return left > 0 && ChimeraConfig.get().flywheelPreload() ? left : 0;
    }

    /** Takes {@code nanos} a draw has waited off what is left. */
    public static void spent(long nanos) {
        GAME.spend(nanos);
    }

    void begin() {
        frames = FRAMES;
        waited = 0;
    }

    void count(boolean loadingScreen) {
        if (loadingScreen && !loading) begin();
        loading = loadingScreen;
        if (loadingScreen) {
            frames = FRAMES;
        } else if (frames > 0 && --frames == 0 && waited > 0) {
            LOGGER.debug("[chimera] flywheel: loading waited {} ms for parts", waited / 1_000_000);
        }
    }

    long remaining() {
        return frames > 0 ? Math.max(0, LIMIT_NANOS - waited) : 0;
    }

    void spend(long nanos) {
        waited += nanos;
    }
}
