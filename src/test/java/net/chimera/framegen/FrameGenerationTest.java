// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameGenerationTest {
    @Test
    void aStartThatNeverReachedAFrameIsNotRepeated(@TempDir Path folder) {
        assertTrue(FrameGeneration.beginStart(folder), "a first start goes ahead");
        assertTrue(Files.exists(folder.resolve(FrameGeneration.STARTING)));
        assertFalse(FrameGeneration.beginStart(folder), "the mark is still there: the last start crashed");
        assertTrue(FrameGeneration.beginStart(folder), "having stood down once, the next start tries again");
    }

    @Test
    void aStartThatReachedAFrameLeavesNoMark(@TempDir Path folder) {
        assertTrue(FrameGeneration.beginStart(folder));
        FrameGeneration.finishStart(folder);
        assertFalse(Files.exists(folder.resolve(FrameGeneration.STARTING)));
        assertTrue(FrameGeneration.beginStart(folder));
    }

    @Test
    void streamlinesRefusalsReadAsWhatThePlayerCanDo() {
        Streamline.Version none = new Streamline.Version(0, 0, 0);
        Streamline.Requirements requirements = new Streamline.Requirements(0, none, none, none,
                new Streamline.Version(572, 16, 0));
        assertEquals("Frame Generation needs NVIDIA driver 572.16 or newer.",
                FrameGeneration.unsupportedReason(2, requirements));
        assertEquals("Frame Generation needs a newer NVIDIA driver.", FrameGeneration.unsupportedReason(2, null));
        assertTrue(FrameGeneration.unsupportedReason(4, requirements).contains("GPU Scheduling"));
        assertEquals(FrameGeneration.NEEDS_RTX_40, FrameGeneration.unsupportedReason(6, requirements));
        assertEquals(FrameGeneration.NEEDS_RTX_40, FrameGeneration.unsupportedReason(7, requirements));
        assertTrue(FrameGeneration.unsupportedReason(15, requirements).contains("eErrorNGXFailed"));
    }

    @Test
    void aStatusNamesEachOfItsFaults() {
        assertEquals("Reflex isn't running", FrameGeneration.status(1 << 1));
        assertEquals("the window is too small, the camera constants are invalid",
                FrameGeneration.status(1 | 1 << 3));
        assertEquals("status bit 9", FrameGeneration.status(1 << 9));
    }

    @Test
    void theMultiplierStaysWithinWhatTheGpuMakes() {
        FrameGenerationSettings four = new FrameGenerationSettings(true, 4, ReflexMode.ON);
        assertEquals(3, four.generatedFrames(5));
        assertEquals(1, four.generatedFrames(1), "a GPU that makes one frame makes one");
        assertEquals(1, four.generatedFrames(0), "an unknown limit is NVIDIA's least");
        assertEquals(6, new FrameGenerationSettings(true, 9, ReflexMode.ON).multiplier());
        assertEquals(2, new FrameGenerationSettings(true, 0, ReflexMode.ON).multiplier());
    }

    @Test
    void frameGenerationKeepsReflexOn() {
        assertEquals(ReflexMode.ON, new FrameGenerationSettings(true, 2, ReflexMode.OFF).reflexInUse());
        assertEquals(ReflexMode.BOOST, new FrameGenerationSettings(true, 2, ReflexMode.BOOST).reflexInUse());
        assertEquals(ReflexMode.OFF, new FrameGenerationSettings(false, 2, ReflexMode.OFF).reflexInUse());
        assertEquals(ReflexMode.ON, new FrameGenerationSettings(false, 2, null).reflex());
    }

    @Test
    void onlyAFolderWithEveryLibraryIsReady(@TempDir Path folder) throws IOException {
        assertFalse(StreamlineLibraries.ready(folder));
        for (StreamlineLibraries.Library library : StreamlineLibraries.ALL) {
            Files.writeString(folder.resolve(library.name()), "not NVIDIA's");
        }
        assertFalse(StreamlineLibraries.ready(folder), "Streamline's own files must be this version's");
    }

    @Test
    void theLayoutFileNamesEveryStructChimeraFills() {
        assertEquals(144, SlLayout.struct("Preferences").size());
        assertEquals(5, SlLayout.struct("DLSSGOptions").version());
        assertEquals(32, SlLayout.offset("ViewportHandle.value"));
        assertEquals(0x2000e0010fedcL, SlLayout.sdkVersion());
    }
}
