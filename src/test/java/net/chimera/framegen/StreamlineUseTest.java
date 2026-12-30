// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.fsr.FsrVersion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Whom Auto starts Streamline for, launch after launch. */
final class StreamlineUseTest {
    private static final FrameGenerationSettings OFF = FrameGenerationSettings.DEFAULT;
    private static final FrameGenerationSettings DLSS = new FrameGenerationSettings(true, 2, ReflexMode.OFF);
    private static final FrameGenerationSettings REFLEX = new FrameGenerationSettings(false, 2, ReflexMode.ON);
    private static final FrameGenerationSettings AMDS = new FrameGenerationSettings(FrameGenerationMethod.FSR, 2,
            FsrVersion.AUTO, ReflexMode.ON);

    /** The count as the settings hold it from one launch to the next. */
    private StreamlineUse use = StreamlineUse.NONE;

    /** Whether Streamline started in one launch with {@code saved}. */
    private boolean launch(FrameGenerationSettings saved, StreamlineStart ready, boolean nvidia) {
        boolean starts = use.starts(saved, ready);
        use = new StreamlineUse(use.next(saved, ready, nvidia, starts && !nvidia).launches());
        return starts;
    }

    private boolean auto(FrameGenerationSettings saved) {
        return launch(saved, StreamlineStart.AUTO, true);
    }

    @Test
    void whoNeverUsesItNeverStartsIt() {
        for (int launch = 0; launch < 30; launch++) {
            assertFalse(auto(OFF));
            assertEquals(StreamlineUse.NONE, use, "and nothing is written for it");
        }
    }

    @Test
    void itStaysReadyForTenLaunchesAfterItsLastUse() {
        for (FrameGenerationSettings used : new FrameGenerationSettings[] {DLSS, REFLEX}) {
            assertTrue(auto(used));
            for (int launch = 1; launch <= 10; launch++) assertTrue(auto(OFF), "launch " + launch);
            for (int launch = 0; launch < 3; launch++) assertFalse(auto(OFF));
        }
        assertTrue(auto(REFLEX), "what is on always starts");
        assertTrue(auto(OFF));
        assertTrue(auto(REFLEX));
        for (int launch = 1; launch <= 10; launch++) assertTrue(auto(OFF), "counted anew: launch " + launch);
        assertFalse(auto(OFF));
    }

    /** As it is after the download, or turning something on in game. */
    @Test
    void aUseInGameCounts() {
        use = StreamlineUse.NOW;
        for (int launch = 1; launch <= 10; launch++) assertTrue(auto(OFF));
        assertFalse(auto(OFF));
    }

    @Test
    void onAndOffDontCount() {
        for (int launch = 0; launch < 30; launch++) assertTrue(launch(OFF, StreamlineStart.ON, true));
        use = StreamlineUse.NOW;
        assertFalse(launch(OFF, StreamlineStart.OFF, true));
        assertTrue(launch(DLSS, StreamlineStart.OFF, true), "what is on starts all the same");
    }

    /** Whoever has gone over to AMD's finds that one ready, once it is off again. */
    @Test
    void amdsFrameGenerationEndsIt() {
        use = StreamlineUse.NOW;
        assertFalse(auto(AMDS));
        assertFalse(auto(OFF));
        assertTrue(auto(REFLEX), "Reflex is on again");
    }

    /** The card isn't known before Streamline starts, so a swap costs one start for nothing, whatever is on. */
    @Test
    void anotherVendorsCardStopsItAfterOneStart() {
        for (FrameGenerationSettings saved : new FrameGenerationSettings[] {OFF, DLSS, REFLEX}) {
            for (StreamlineStart ready : StreamlineStart.values()) {
                use = StreamlineUse.NOW;
                launch(saved, ready, false);
                for (int launch = 0; launch < 12; launch++) {
                    StreamlineUse before = use;
                    assertFalse(launch(saved, ready, false), saved + " " + ready);
                    assertEquals(before, use, "nothing more to write");
                }
            }
        }
    }

    /** Back on NVIDIA's, one start finds that out and the next has what is on. */
    @Test
    void theCardComesBack() {
        use = StreamlineUse.NOW;
        launch(DLSS, StreamlineStart.AUTO, false);
        assertFalse(auto(DLSS));
        assertTrue(auto(DLSS));
        launch(OFF, StreamlineStart.ON, false);
        assertFalse(launch(OFF, StreamlineStart.ON, true));
        assertTrue(launch(OFF, StreamlineStart.ON, true));
        launch(OFF, StreamlineStart.AUTO, false);
        assertFalse(auto(OFF));
        assertFalse(auto(OFF), "and nothing asks for it");
    }

    /** On a card without it a player who never asked is left alone, down to the settings file. */
    @Test
    void anotherCardWritesNothingForWhoNeverAsked() {
        launch(OFF, StreamlineStart.AUTO, false);
        assertEquals(StreamlineUse.NONE, use);
    }

    /** Streamline that couldn't start isn't tried at every launch for nothing. */
    @Test
    void aFailedStartEndsAuto() {
        assertEquals(StreamlineUse.NONE, StreamlineUse.NOW.next(OFF, StreamlineStart.AUTO, true, true));
        assertEquals(StreamlineUse.NOW, StreamlineUse.NOW.next(DLSS, StreamlineStart.AUTO, true, true),
                "with something on it may run next time, as after a driver's update");
    }

    @Test
    void aNumberNobodySavedCountsForNone() {
        for (int launches : new int[] {-2, 11, 5000, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertEquals(StreamlineUse.NONE, new StreamlineUse(launches));
        }
    }
}
