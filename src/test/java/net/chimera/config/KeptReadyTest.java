// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.config;

import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.GenerationStart;
import net.chimera.framegen.ReflexMode;
import net.chimera.framegen.StartGuard;
import net.chimera.framegen.StreamlineStart;
import net.chimera.framegen.StreamlineUse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What starts with the game for frame generation, and what becomes of it when a start closes the game. */
final class KeptReadyTest {
    private static final String MARK = "frame-generation.starting";

    @TempDir
    private Path root;

    private ChimeraConfig config() {
        return ChimeraConfig.load(root.resolve("chimera.properties"));
    }

    private Path folder(FrameGenerationMethod vendor) {
        try {
            return Files.createDirectories(root.resolve(vendor.name()));
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }

    /** The game's start on a machine that can run both vendors'. */
    private GenerationStart start(ChimeraConfig config) {
        return GenerationStart.of(config, () -> null, folder(FrameGenerationMethod.DLSS),
                folder(FrameGenerationMethod.FSR));
    }

    @Test
    void nothingIsKeptReadyUntilAsked() throws IOException {
        ChimeraConfig fresh = config();
        assertEquals(StreamlineStart.AUTO, fresh.streamlineStart());
        assertEquals(StreamlineUse.NONE, fresh.streamlineUse());
        assertNull(start(fresh).streamline());
        fresh.setStreamlineUse(StreamlineUse.NONE);
        assertFalse(Files.exists(root.resolve("chimera.properties")), "a start that changes nothing writes nothing");
        fresh.setStreamlineStart(StreamlineStart.ON);
        assertEquals(StreamlineStart.ON, config().streamlineStart());
        assertEquals(FrameGenerationSettings.DEFAULT, config().frameGeneration(), "ready turns nothing on");
        for (String nonsense : List.of("frameGenerationReady=BOTH\nstreamlineLaunches=ten\n",
                "frameGenerationReady=\nstreamlineLaunches=5000\n", "streamlineLaunches=99999999999999\n")) {
            Files.writeString(root.resolve("chimera.properties"), nonsense, StandardCharsets.ISO_8859_1);
            assertEquals(StreamlineStart.AUTO, config().streamlineStart(), nonsense);
            assertEquals(StreamlineUse.NONE, config().streamlineUse(), nonsense);
        }
    }

    /** Turned on in game or found on at the start, both settings leave Streamline ready for the starts to come. */
    @Test
    void turningOneOnKeepsStreamlineReady() {
        ChimeraConfig config = config();
        config.setFrameGeneration(FrameGenerationMethod.FSR);
        assertEquals(StreamlineUse.NONE, config().streamlineUse(), "AMD's is none of them");
        config.setReflex(ReflexMode.ON);
        assertEquals(StreamlineUse.NONE, config().streamlineUse(), "Reflex only waits beside it");
        config.setFrameGeneration(FrameGenerationMethod.OFF);
        assertEquals(StreamlineUse.NOW, config().streamlineUse());
        config.setReflex(ReflexMode.OFF);
        assertNotNull(start(config()).streamline(), "both are off, and it is ready");
    }

    /** Only what asked for the vendor's library is turned off; the other's crashed nothing. */
    @Test
    void aCrashTurnsOffAllThatAskedForIt() {
        for (FrameGenerationMethod vendor : List.of(FrameGenerationMethod.DLSS, FrameGenerationMethod.FSR)) {
            ChimeraConfig config = config();
            config.setFrameGeneration(vendor);
            config.setReflex(ReflexMode.ON);
            config.setStreamlineStart(StreamlineStart.ON);
            config.setStreamlineUse(StreamlineUse.NOW);
            GenerationStart.standDown(config, vendor, "");
            boolean nvidias = vendor == FrameGenerationMethod.DLSS;
            assertFalse(config.frameGeneration().enabled(), vendor.name());
            assertEquals(nvidias ? StreamlineStart.OFF : StreamlineStart.ON, config.streamlineStart(), vendor.name());
            assertEquals(nvidias ? StreamlineUse.NONE : StreamlineUse.NOW, config.streamlineUse(), vendor.name());
            assertEquals(nvidias ? ReflexMode.OFF : ReflexMode.ON, config.frameGeneration().reflex(), vendor.name());
        }
    }

    /** A machine where each vendor's library closes the game: once for each, whatever is set, and never again. */
    @Test
    void noMixOfSettingsRepeatsACrash() {
        for (FrameGenerationMethod method : FrameGenerationMethod.values()) {
            for (ReflexMode reflex : ReflexMode.values()) {
                for (StreamlineStart ready : StreamlineStart.values()) {
                    ChimeraConfig config = config();
                    config.setFrameGeneration(method);
                    config.setReflex(reflex);
                    config.setStreamlineStart(ready);
                    config.setStreamlineUse(StreamlineUse.NOW);
                    List<FrameGenerationMethod> crashed = new ArrayList<>();
                    boolean last = false;
                    for (int launch = 0; launch < 8; launch++) {
                        int before = crashed.size();
                        launch(crashed);
                        boolean now = crashed.size() > before;
                        assertFalse(last && now, "two games in a row: " + crashed);
                        last = now;
                    }
                    String mix = method + ", Reflex " + reflex + ", ready " + ready + ": " + crashed;
                    assertEquals(new HashSet<>(crashed).size(), crashed.size(), mix);
                    assertNull(start(config()).streamline(), mix);
                    assertFalse(config().frameGeneration().enabled(), mix);
                }
            }
        }
    }

    /** One launch, whose marks stay where a library closes it. */
    private void launch(List<FrameGenerationMethod> crashed) {
        ChimeraConfig config = config();
        GenerationStart start = start(config);
        if (start.streamline() != null) {
            crashed.add(FrameGenerationMethod.DLSS);
        } else if (config.frameGeneration().method() == FrameGenerationMethod.FSR) {
            assertTrue(new StartGuard(folder(FrameGenerationMethod.FSR).resolve(MARK)).start("swapchain", "library"));
            crashed.add(FrameGenerationMethod.FSR);
        }
    }

    /** The page says something was turned off only of what was on. */
    @Test
    void onlyWhatWasOnReadsAsTurnedOff() {
        ChimeraConfig config = config();
        config.setStreamlineStart(StreamlineStart.ON);
        assertNotNull(start(config).streamline());
        GenerationStart ready = start(config);
        assertNull(ready.streamline());
        assertNotNull(ready.readyTurnedOff());
        assertNull(ready.turnedOff(), "Frame Generation was off");
        assertNull(ready.reflexTurnedOff(), "and so was Reflex");
        config.setReflex(ReflexMode.ON);
        assertNotNull(start(config).streamline());
        GenerationStart reflex = start(config);
        assertNotNull(reflex.reflexTurnedOff());
        assertNull(reflex.readyTurnedOff());
        assertNull(start(config).reflexTurnedOff(), "said once");
        config.setStreamlineStart(StreamlineStart.AUTO);
        config.setStreamlineUse(StreamlineUse.NOW);
        assertNotNull(start(config).streamline());
        assertNotNull(start(config).readyTurnedOff());
        assertEquals(StreamlineStart.AUTO, config.streamlineStart(), "it waits for the next use");
        assertNull(start(config).streamline());
    }

    /** AMD's library loads long after the start, so its mark is read at the next one, whoever starts then. */
    @Test
    void amdsCrashIsReadAtTheNextStart() {
        ChimeraConfig config = config();
        config.setFrameGeneration(FrameGenerationMethod.FSR);
        config.setReflex(ReflexMode.ON);
        launch(new ArrayList<>());
        GenerationStart next = start(config);
        assertNotNull(next.turnedOff());
        assertFalse(config.frameGeneration().enabled());
        assertEquals(ReflexMode.ON, config.frameGeneration().reflex(), "NVIDIA's had no part in it");
        assertTrue(next.plain());
        assertNull(next.streamline(), "nor does it start right after a crash");
        GenerationStart after = start(config);
        assertNotNull(after.streamline(), "Reflex runs again");
        assertFalse(after.plain());
        assertNull(after.turnedOff(), "said once");
    }

    /**
     * Auto's last launch counts as over once the device stands, and may still die while the mods load. The mark it
     * leaves is that launch's, not that of the one, weeks later, in which the player turns something on.
     */
    @Test
    void aMarkIsNeverLeftForALaterStart() {
        ChimeraConfig config = config();
        config.setStreamlineUse(new StreamlineUse(1));
        assertNotNull(start(config).streamline());
        config.setStreamlineUse(config.streamlineUse().next(config.frameGeneration(), StreamlineStart.AUTO, true,
                false));
        assertEquals(StreamlineUse.NONE, config.streamlineUse());
        assertTrue(start(config).plain(), "the next start reads it, though nothing asks for Streamline");
        config.setFrameGeneration(FrameGenerationMethod.DLSS);
        assertNotNull(start(config).streamline());
        assertTrue(config.frameGeneration().enabled());
    }

    /** NVIDIA's crash is none of AMD's, which the player may have gone over to since. */
    @Test
    void aMarkTurnsOffNothingOfTheOthers() {
        ChimeraConfig config = config();
        config.setReflex(ReflexMode.ON);
        assertNotNull(start(config).streamline());
        config.setFrameGeneration(FrameGenerationMethod.FSR);
        GenerationStart next = start(config);
        assertTrue(next.plain());
        assertNull(next.turnedOff());
        assertEquals(FrameGenerationMethod.FSR, config.frameGeneration().method());
        assertNotNull(next.reflexTurnedOff());
    }

    /** Where a crash would leave no mark it would come at every start, so only what is on is worth that. */
    @Test
    void anUnwritableFolderKeepsNothingReady() throws IOException {
        Path nowhere = Files.writeString(root.resolve("a file"), "").resolve("dlss");
        ChimeraConfig config = config();
        config.setStreamlineStart(StreamlineStart.ON);
        assertNull(GenerationStart.of(config, () -> null, nowhere, folder(FrameGenerationMethod.FSR)).streamline());
        config.setReflex(ReflexMode.ON);
        assertNotNull(GenerationStart.of(config, () -> null, nowhere, folder(FrameGenerationMethod.FSR)).streamline());
    }

    /** Where the machine or its libraries stand against it nothing starts, and the setting waits for the next one. */
    @Test
    void whatCantStartLeavesNoMark() {
        ChimeraConfig config = config();
        config.setStreamlineStart(StreamlineStart.ON);
        for (int launch = 0; launch < 2; launch++) {
            GenerationStart blocked = GenerationStart.of(config, () -> "Needs NVIDIA's Streamline libraries.",
                    folder(FrameGenerationMethod.DLSS), folder(FrameGenerationMethod.FSR));
            assertNull(blocked.streamline());
            assertNull(blocked.readyTurnedOff());
        }
        assertFalse(Files.exists(folder(FrameGenerationMethod.DLSS).resolve(MARK)));
        assertEquals(StreamlineStart.ON, config.streamlineStart());
    }
}
