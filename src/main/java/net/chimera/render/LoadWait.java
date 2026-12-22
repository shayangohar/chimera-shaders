// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.google.common.util.concurrent.Uninterruptibles;
import net.chimera.config.ChimeraConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * How long frames may wait for the programs of Create's parts. While a world or a pack loads they wait, up to
 * {@link #LIMIT_NANOS} in all, so the parts are there from the start; in play a part shows once its program is
 * ready. Render thread only.
 */
public final class LoadWait {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final long LIMIT_NANOS = 5_000_000_000L;
    /** How long after a load its parts may still arrive, as their chunks compile; the waits don't count. */
    static final long SETTLE_NANOS = 3_000_000_000L;
    public static final LoadWait GAME = new LoadWait(() -> ChimeraConfig.get().flywheelPreload());

    private final BooleanSupplier on;
    private boolean open;
    /** When the load closes, once a frame of the level has started the clock. */
    private long closes;
    private boolean timed;
    private long waited;
    private boolean loading;

    /** Waits only while {@code on}. */
    LoadWait(BooleanSupplier on) {
        this.on = on;
    }

    /** Opens a load: a pack's, with none of its parts' programs built, or a world's. */
    void begin() {
        open = true;
        timed = false;
        waited = 0;
    }

    /** Follows a frame of the level at {@code now}, parts or not; {@code loadingScreen} while one covers it. */
    public void frame(boolean loadingScreen, long now) {
        if (loadingScreen && !loading) begin();
        loading = loadingScreen;
        if (!open) return;
        if (loadingScreen || !timed) {
            closes = now + SETTLE_NANOS;
            timed = true;
        } else if (now - closes >= 0) {
            open = false;
            if (waited > 0) {
                LOGGER.debug("[chimera] flywheel: loading waited {} ms for parts", waited / 1_000_000);
            }
        }
    }

    /** How many nanoseconds a draw may still wait; 0 in play, or with the option off. */
    public long left() {
        return open && waited < LIMIT_NANOS && on.getAsBoolean() ? LIMIT_NANOS - waited : 0;
    }

    /** Takes {@code nanos} a draw has waited off what is left. */
    public void spent(long nanos) {
        waited += nanos;
        closes += nanos;
    }

    /** Whether {@code work} is done, after waiting for it as long as the load allows. */
    boolean done(Future<?> work) {
        if (!work.isDone() && left() > 0) {
            long start = System.nanoTime();
            try {
                Uninterruptibles.getUninterruptibly(work, left(), TimeUnit.NANOSECONDS);
            } catch (ExecutionException | TimeoutException unfinished) {
                // a failure is done too, and told where the result is used
            }
            spent(System.nanoTime() - start);
        }
        return work.isDone();
    }
}
