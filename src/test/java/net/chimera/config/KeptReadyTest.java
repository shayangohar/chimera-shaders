// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.config;

import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.GenerationStart;
import net.chimera.framegen.ReflexMode;
import net.chimera.fsr.Fsr;
import net.chimera.fsr.FsrVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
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

/** What the player keeps ready for every start, and what becomes of it when a start closes the game. */
final class KeptReadyTest {
    @Test
    void nothingIsKeptReadyUntilAsked(@TempDir Path root) throws IOException {
        Path file = root.resolve("chimera.properties");
        ChimeraConfig fresh = ChimeraConfig.load(file);
        assertEquals(FrameGenerationMethod.OFF, fresh.frameGenerationReady());
        assertFalse(fresh.fsr4Ready());
        fresh.setFrameGenerationReady(FrameGenerationMethod.FSR);
        fresh.setFsr4Ready(true);
        ChimeraConfig kept = ChimeraConfig.load(file);
        assertEquals(FrameGenerationMethod.FSR, kept.frameGenerationReady());
        assertTrue(kept.fsr4Ready());
        assertEquals(FrameGenerationSettings.DEFAULT, kept.frameGeneration(), "ready turns nothing on");
        assertEquals(Upscaling.OFF, kept.upscaling());
        Files.writeString(file, "frameGenerationReady=BOTH\nfsr4Ready=yes\n", StandardCharsets.ISO_8859_1);
        ChimeraConfig odd = ChimeraConfig.load(file);
        assertEquals(FrameGenerationMethod.OFF, odd.frameGenerationReady(), "an unknown name reads the default");
        assertFalse(odd.fsr4Ready(), "neither true nor false reads the default");
    }

    /** Only what asked for the vendor's part is turned off; the other's crashed nothing. */
    @Test
    void aCrashTurnsOffAllThatAskedForIt(@TempDir Path root) {
        for (FrameGenerationMethod part : List.of(FrameGenerationMethod.DLSS, FrameGenerationMethod.FSR)) {
            for (FrameGenerationMethod ready : FrameGenerationMethod.values()) {
                ChimeraConfig config = ChimeraConfig.load(root.resolve("chimera.properties"));
                config.setFrameGeneration(part);
                config.setReflex(ReflexMode.ON);
                config.setFrameGenerationReady(ready);
                GenerationStart.standDown(config, part, "");
                String mix = part + " closed the game with " + ready + " kept ready";
                assertFalse(config.frameGeneration().enabled(), mix);
                assertEquals(ready == part ? FrameGenerationMethod.OFF : ready, config.frameGenerationReady(), mix);
                assertEquals(part == FrameGenerationMethod.DLSS ? ReflexMode.OFF : ReflexMode.ON,
                        config.frameGeneration().reflex(), mix);
            }
        }
    }

    /** A driver that dies at every start closes the game once for each vendor asked for, and never again. */
    @Test
    void noMixOfSettingsRepeatsACrash(@TempDir Path root) {
        Path file = root.resolve("chimera.properties");
        for (FrameGenerationMethod method : FrameGenerationMethod.values()) {
            for (ReflexMode reflex : ReflexMode.values()) {
                for (FrameGenerationMethod ready : FrameGenerationMethod.values()) {
                    ChimeraConfig config = ChimeraConfig.load(file);
                    config.setFrameGeneration(method);
                    config.setReflex(reflex);
                    config.setFrameGenerationReady(ready);
                    List<FrameGenerationMethod> crashed = new ArrayList<>();
                    for (int launch = 0; launch < 8; launch++) {
                        FrameGenerationMethod part = start(ChimeraConfig.load(file), root).part();
                        // its mark stays, as the game closes here
                        if (part != FrameGenerationMethod.OFF) crashed.add(part);
                    }
                    String mix = method + ", Reflex " + reflex + ", ready " + ready + ": " + crashed;
                    assertEquals(new HashSet<>(crashed).size(), crashed.size(), mix);
                    ChimeraConfig after = ChimeraConfig.load(file);
                    assertEquals(FrameGenerationMethod.OFF,
                            after.frameGeneration().starts(after.frameGenerationReady()), mix);
                }
            }
        }
    }

    /** The game's start on a machine that can run both vendors', whose folders are in {@code root}. */
    private static GenerationStart start(ChimeraConfig config, Path root) {
        return GenerationStart.of(config, part -> null, part -> {
            try {
                return Files.createDirectories(root.resolve(part.name()));
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }

    /** The page says something was turned off only of what was on. */
    @Test
    void onlyWhatWasOnReadsAsTurnedOff(@TempDir Path root) {
        ChimeraConfig config = ChimeraConfig.load(root.resolve("chimera.properties"));
        config.setFrameGenerationReady(FrameGenerationMethod.DLSS);
        assertNotNull(start(config, root).mark());
        GenerationStart ready = start(config, root);
        assertEquals(FrameGenerationMethod.OFF, ready.part());
        assertNotNull(ready.readyTurnedOff());
        assertNull(ready.turnedOff(), "Frame Generation was off");
        assertNull(ready.reflexTurnedOff(), "and so was Reflex");
        config.setReflex(ReflexMode.ON);
        config.setFrameGenerationReady(FrameGenerationMethod.FSR);
        start(config, root);
        GenerationStart reflex = start(config, root);
        assertNotNull(reflex.reflexTurnedOff());
        assertNull(reflex.readyTurnedOff(), "AMD's had no part in it");
        assertEquals(FrameGenerationMethod.FSR, config.frameGenerationReady());
    }

    /** Where the machine or its libraries stand against it nothing starts, and the setting waits for the next one. */
    @Test
    void whatCantStartLeavesNoMark(@TempDir Path root) throws IOException {
        ChimeraConfig config = ChimeraConfig.load(root.resolve("chimera.properties"));
        config.setFrameGenerationReady(FrameGenerationMethod.FSR);
        for (int launch = 0; launch < 2; launch++) {
            GenerationStart blocked = GenerationStart.of(config, part -> "Needs AMD's FSR libraries.", part -> root);
            assertEquals(FrameGenerationMethod.OFF, blocked.part());
            assertNull(blocked.mark());
            assertNull(blocked.readyTurnedOff());
        }
        assertFalse(Files.exists(root.resolve("frame-generation.starting")));
        assertEquals(FrameGenerationMethod.FSR, config.frameGenerationReady());
    }

    /** Whatever the mark names, as a start that crashed before it was named would crash again. */
    @Test
    void aCrashOfFsr4IsNotKeptReady(@TempDir Path root) {
        Path file = root.resolve("chimera.properties");
        for (String ran : List.of("", Fsr.DEVICE_MARK, "4.1.2", "3.1.6")) {
            for (Upscaling method : Upscaling.values()) {
                ChimeraConfig config = ChimeraConfig.load(file);
                config.setUpscaling(method);
                config.setFsrVersion(FsrVersion.AUTO);
                config.setFsr4Ready(true);
                Fsr.StoodDown off = Fsr.standDown(config, ran);
                assertNotNull(off.ready(), ran);
                assertEquals(method == Upscaling.FSR, off.upscaling() != null, method + " reads as turned off");
                ChimeraConfig next = ChimeraConfig.load(file);
                assertFalse(next.fsr4Ready(), method + " running '" + ran + "'");
                assertEquals(method == Upscaling.DLSS ? Upscaling.DLSS : Upscaling.OFF, next.upscaling(),
                        "NVIDIA's had no part in it");
            }
        }
    }
}
