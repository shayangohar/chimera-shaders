// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.dlss.DlssGpu;
import net.chimera.fsr.FsrVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class FrameGenerationTest {
    @Test
    void aStartThatDiedBeforeItsFirstPresentIsNotRepeated(@TempDir Path folder) {
        Path mark = folder.resolve("starting");
        assertTrue(new StartGuard(mark).begin(), "a first start goes ahead");
        assertTrue(Files.exists(mark));
        assertFalse(new StartGuard(mark).begin(), "the mark is still there: the last start crashed");
        assertFalse(Files.exists(mark), "a start that stood down leaves no mark");
        assertTrue(new StartGuard(mark).begin(), "having stood down once, the next start tries again");
    }

    /** The next session can say what the last was doing when it closed. */
    @Test
    void theMarkNamesWhatRan(@TempDir Path folder) {
        Path mark = folder.resolve("starting");
        StartGuard crashed = new StartGuard(mark);
        assertTrue(crashed.begin());
        crashed.hold("4.1.2");
        StartGuard next = new StartGuard(mark);
        assertFalse(next.begin());
        assertEquals("4.1.2", next.left());
        next.hold("3.1.6");
        next.follow(false);
        assertFalse(Files.exists(mark), "let go once it ran");
        next.follow(true);
        StartGuard third = new StartGuard(mark);
        assertFalse(third.begin());
        assertEquals("3.1.6", third.left(), "a menu came between its first frames");
    }

    /** A version is safe once it has shown its frames, not once another has in its place. */
    @Test
    void onlyWhatShowedFramesIsProven(@TempDir Path folder) {
        Path mark = folder.resolve("starting");
        StartGuard guard = new StartGuard(mark);
        assertTrue(guard.begin());
        assertTrue(guard.start("swapchain", "3.1.7"));
        assertTrue(guard.start("generator", "4.0.2"));
        // refused by AMD
        assertTrue(guard.start("generator", "3.1.6"));
        guard.prove();
        guard.follow(false);
        assertFalse(guard.start("swapchain", "3.1.7"), "a resize makes both again");
        assertFalse(guard.start("generator", "3.1.6"));
        assertFalse(Files.exists(mark));
        assertTrue(guard.start("generator", "4.0.2"));
        StartGuard next = new StartGuard(mark);
        assertFalse(next.begin());
        assertEquals("generator 4.0.2", next.left());
    }

    /** The mark is there only where a crash would be Streamline's, so a crash in a menu turns nothing off. */
    @Test
    void theMarkIsHeldOnlyThroughStreamlinesOwnStretches(@TempDir Path folder) {
        Path mark = folder.resolve("starting");
        StartGuard guard = new StartGuard(mark);
        assertTrue(guard.begin());
        // the first present went through
        guard.follow(false);
        assertFalse(Files.exists(mark));
        // frames are asked for, for the first time
        guard.follow(true);
        assertTrue(Files.exists(mark));
        guard.follow(true);
        assertTrue(Files.exists(mark), "asked again, the mark stays");
        // one showed
        guard.follow(false);
        assertFalse(Files.exists(mark));
        assertTrue(new StartGuard(folder.resolve("starting")).begin(), "the session after a clean one goes ahead");
    }

    @Test
    void streamlinesRefusalsReadAsWhatThePlayerCanDo() {
        Streamline.Version driver = new Streamline.Version(572, 16, 0);
        assertEquals("Needs NVIDIA driver 572.16 or newer.", FrameGeneration.unsupportedReason(2, driver));
        assertEquals("Needs a newer NVIDIA driver.", FrameGeneration.unsupportedReason(2, null));
        assertEquals("Needs a newer NVIDIA driver.",
                FrameGeneration.unsupportedReason(2, new Streamline.Version(0, 0, 0)));
        assertTrue(FrameGeneration.unsupportedReason(4, driver).contains("GPU Scheduling"));
        assertEquals(FrameGeneration.NEEDS_RTX_40, FrameGeneration.unsupportedReason(6, driver));
        assertEquals(FrameGeneration.NEEDS_RTX_40, FrameGeneration.unsupportedReason(7, driver));
        assertTrue(FrameGeneration.unsupportedReason(15, driver).contains("eErrorNGXFailed"));
    }

    /** A PC with both vendors' cards has NVIDIA's driver too while the game runs on the Radeon. */
    @Test
    void nvidiasPartIsForTheCardTheGameRunsOn() {
        DlssGpu radeon = new DlssGpu("AMD Radeon RX 7900 XTX", false, false);
        DlssGpu older = new DlssGpu("NVIDIA GeForce RTX 3080", true, false);
        DlssGpu newer = new DlssGpu("NVIDIA GeForce RTX 5080", true, true);
        assertEquals(FrameGeneration.NEEDS_RTX_40, FrameGeneration.gpuBlock(radeon, true));
        assertTrue(FrameGeneration.gpuBlock(radeon, false).contains("NVIDIA"), "Reflex");
        assertTrue(FrameGeneration.gpuBlock(null, false).contains("NVIDIA"), "no NVIDIA driver");
        assertEquals(FrameGeneration.NEEDS_RTX_40, FrameGeneration.gpuBlock(older, true));
        assertNull(FrameGeneration.gpuBlock(older, false), "Reflex runs on it");
        assertNull(FrameGeneration.gpuBlock(newer, true));
        assertTrue(FrameGeneration.reflexAlone(true, older, () -> Streamline.OK));
        assertFalse(FrameGeneration.reflexAlone(true, radeon, () -> Streamline.OK), "Streamline says yes of any card");
        assertFalse(FrameGeneration.reflexAlone(true, older, () -> Streamline.FEATURE_MISSING));
        assertFalse(FrameGeneration.reflexAlone(false, older, () -> Streamline.OK), "neither on nor kept ready");
        assertEquals(FrameGeneration.NEEDS_LIBRARIES, FrameGeneration.block(older, false, () -> false),
                "Reflex is a download away");
        assertEquals(FrameGeneration.NEEDS_RTX_40, FrameGeneration.block(older, true, () -> false));
        assertNull(FrameGeneration.block(older, false, () -> true));
    }

    @Test
    void aStatusNamesEachOfItsFaults() {
        assertEquals("Reflex isn't running", StreamlineGenerator.status(1 << 1));
        assertEquals("the window is too small, the camera constants are invalid",
                StreamlineGenerator.status(1 | 1 << 3));
        assertEquals("status bit 9", StreamlineGenerator.status(1 << 9));
    }

    @Test
    void theMultiplierStaysWithinStreamlinesRange() {
        assertEquals(6, new FrameGenerationSettings(true, 9, ReflexMode.ON).multiplier());
        assertEquals(2, new FrameGenerationSettings(true, 0, ReflexMode.ON).multiplier());
    }

    @Test
    void reflexRunsAloneAndFrameGenerationHoldsItOn() {
        assertEquals(ReflexMode.ON, new FrameGenerationSettings(true, 2, ReflexMode.OFF).reflexInUse());
        assertEquals(ReflexMode.BOOST, new FrameGenerationSettings(true, 2, ReflexMode.BOOST).reflexInUse());
        assertEquals(ReflexMode.BOOST, new FrameGenerationSettings(false, 2, ReflexMode.BOOST).reflexInUse(),
                "Reflex runs without Frame Generation");
        assertEquals(ReflexMode.OFF, new FrameGenerationSettings(false, 2, ReflexMode.OFF).reflexInUse());
        assertEquals(ReflexMode.OFF, new FrameGenerationSettings(false, 2, null).reflex(), "off until picked");
    }

    /** What is on starts whatever else is kept ready, and with nothing on or kept ready nothing starts. */
    @Test
    void whatIsOnStartsBeforeWhatIsKeptReady() {
        for (FrameGenerationMethod ready : FrameGenerationMethod.values()) {
            for (FsrVersion version : FsrVersion.values()) {
                for (ReflexMode reflex : ReflexMode.values()) {
                    assertEquals(FrameGenerationMethod.DLSS, new FrameGenerationSettings(FrameGenerationMethod.DLSS, 2,
                            version, reflex).starts(ready));
                    assertEquals(FrameGenerationMethod.FSR, new FrameGenerationSettings(FrameGenerationMethod.FSR, 2,
                            version, reflex).starts(ready), "AMD's leaves Reflex waiting");
                    assertEquals(reflex == ReflexMode.OFF ? ready : FrameGenerationMethod.DLSS,
                            new FrameGenerationSettings(FrameGenerationMethod.OFF, 2, version, reflex).starts(ready),
                            "Reflex " + reflex + " is NVIDIA's");
                }
            }
        }
        assertEquals(FrameGenerationMethod.OFF, FrameGenerationSettings.DEFAULT.starts(FrameGenerationMethod.OFF));
    }

    @Test
    void onlyAFolderWithEveryLibraryIsReady(@TempDir Path folder) throws IOException {
        assertFalse(StreamlineLibraries.ready(folder));
        for (StreamlineLibraries.Library library : StreamlineLibraries.ALL) {
            Files.writeString(folder.resolve(library.name()), "not NVIDIA's");
        }
        assertFalse(StreamlineLibraries.ready(folder), "Streamline's own files must be this version's");
    }

    /** NVIDIA's real libraries are ready, until one is cut short or changed; asked often, hashed once a state. */
    @Test
    void theRealLibrariesAreReadyUntilOneChanges(@TempDir Path folder) throws IOException {
        String real = System.getProperty("chimera.streamline.dir", "");
        assumeTrue(!real.isEmpty(), "runs with -Pchimera.streamline.dir=<folder of Streamline's libraries>");
        for (StreamlineLibraries.Library library : StreamlineLibraries.ALL) {
            Files.copy(Path.of(real, library.name()), folder.resolve(library.name()));
        }
        assertTrue(StreamlineLibraries.ready(folder));
        assertTrue(StreamlineLibraries.ready(folder), "asked again, as a page rebuild asks");
        // NVIDIA's own library may be a newer one, but not a stub
        Path generation = folder.resolve("nvngx_dlssg.dll");
        byte[] whole = Files.readAllBytes(generation);
        Files.write(generation, Arrays.copyOf(whole, 1024));
        assertFalse(StreamlineLibraries.ready(folder), "a library cut short");
        Files.write(generation, whole);
        assertTrue(StreamlineLibraries.ready(folder));
        Path interposer = folder.resolve("sl.interposer.dll");
        byte[] changed = Files.readAllBytes(interposer);
        changed[changed.length - 1] ^= 1;
        Files.write(interposer, changed);
        Files.setLastModifiedTime(interposer, FileTime.fromMillis(System.currentTimeMillis() + 5_000));
        assertFalse(StreamlineLibraries.ready(folder), "Streamline's own files must be unchanged");
    }

    @Test
    void theLayoutFileNamesEveryStructChimeraFills() {
        assertEquals(144, SlLayout.struct("Preferences").size());
        assertEquals(5, SlLayout.struct("DLSSGOptions").version());
        assertEquals(447, SlLayout.offset("Constants.reset"));
        assertEquals(0x2000e0010fedcL, SlLayout.sdkVersion());
    }
}
