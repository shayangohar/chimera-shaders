// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

/** The frames drawn and the frames shown each second, over every whole second of presents. */
final class PresentRate {
    private static final long SECOND_NANOS = 1_000_000_000L;

    private boolean counting;
    private long since;
    private int drawnSince;
    private int shownSince;
    private int drawn;
    private int shown;

    /** One present at {@code nanos}, which put {@code frames} on screen: the drawn one and those generated. */
    void present(int frames, long nanos) {
        if (!counting) {
            counting = true;
            since = nanos;
            return;
        }
        drawnSince++;
        shownSince += frames;
        long elapsed = nanos - since;
        if (elapsed < SECOND_NANOS) return;
        drawn = (int) Math.round(drawnSince * (double) SECOND_NANOS / elapsed);
        shown = (int) Math.round(shownSince * (double) SECOND_NANOS / elapsed);
        drawnSince = 0;
        shownSince = 0;
        since = nanos;
    }

    /** Frames the game drew a second; zero until a second has passed. */
    int drawn() {
        return drawn;
    }

    /** Frames shown a second, generated ones among them. */
    int shown() {
        return shown;
    }
}
