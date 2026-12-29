// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.config.ChimeraConfig;
import net.chimera.fsr.Fsr;
import net.chimera.fsr.FsrVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * How the game starts for frame generation, settled once from the saved settings: with NVIDIA's Streamline and its mark
 * held in {@code streamline}, or null without; {@code amds} is the mark for AMD's library, should it load. A game that
 * is {@code plain} follows one that a vendor's library closed, and has nothing that is only to be ready. The rest are
 * for the player, on what that crash has turned off: Frame Generation, Reflex, and keeping them ready, each null where
 * it was off already.
 */
public record GenerationStart(GenerationMark streamline, GenerationMark amds, boolean plain, String turnedOff,
                              String reflexTurnedOff, String readyTurnedOff) {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** Before the start, and where there is none. */
    static final GenerationStart NOTHING = new GenerationStart(null, null, false, null, null, null);
    private static final String MARK = "frame-generation.starting";
    private static final String TURNED_OFF = "Turned off: the game closed unexpectedly while it started.";

    /**
     * What {@code config} asks for: Streamline unless {@code block} has something against it. Each vendor's mark is in
     * its folder. Where one closed the last game, all that asked for it is turned off and neither starts: two that both
     * fail would close two games in a row.
     */
    public static GenerationStart of(ChimeraConfig config, Supplier<String> block, Path nvidias, Path amds) {
        StartGuard amd = new StartGuard(amds.resolve(MARK));
        StartGuard nvidia = new StartGuard(nvidias.resolve(MARK));
        // both are read at every start, as one left lying would be laid at a later start's door
        boolean amdsCrash = amd.crashed();
        boolean nvidiasCrash = nvidia.crashed();
        GenerationMark idle = GenerationMark.idle(amd);
        if (amdsCrash || nvidiasCrash) return afterCrash(config, idle, amdsCrash ? amd.left() : null, nvidiasCrash);
        FrameGenerationSettings saved = config.frameGeneration();
        StreamlineStart ready = config.streamlineStart();
        GenerationStart without = new GenerationStart(null, idle, false, null, null, null);
        if (!config.streamlineUse().starts(saved, ready)) return without;
        String blocked = block.get();
        if (blocked != null) {
            // nothing was tried: the page asks again, as the libraries may arrive this session
            LOGGER.warn("[chimera] Streamline not started: {}", blocked);
            return without;
        }
        nvidia.follow(true);
        if (!saved.usesStreamline() && !nvidia.marked()) {
            LOGGER.warn("[chimera] Streamline not kept ready: its folder can't be written, to note a crash in");
            return without;
        }
        if (!saved.usesStreamline()) LOGGER.info("[chimera] Streamline kept ready ({})", ready);
        return new GenerationStart(GenerationMark.held(nvidia), idle, false, null, null, null);
    }

    /** After a game that AMD's library closed, running {@code amdsLeft}, null where it didn't, or NVIDIA's, or both. */
    private static GenerationStart afterCrash(ChimeraConfig config, GenerationMark idle, String amdsLeft,
            boolean nvidias) {
        String generation = null;
        String reflex = null;
        String ready = null;
        if (amdsLeft != null) {
            LOGGER.warn("[chimera] AMD FSR Frame Generation turned off: the game closed while it started, running '{}'",
                    amdsLeft);
            if (config.frameGeneration().method() == FrameGenerationMethod.FSR) generation = Fsr.closedOn(amdsLeft);
            standDown(config, FrameGenerationMethod.FSR, amdsLeft);
        }
        if (nvidias) {
            LOGGER.warn("[chimera] Streamline turned off: the game closed while it started");
            FrameGenerationSettings saved = config.frameGeneration();
            if (saved.method() == FrameGenerationMethod.DLSS) generation = TURNED_OFF;
            if (saved.reflex() != ReflexMode.OFF) reflex = TURNED_OFF;
            if (config.streamlineStart() != StreamlineStart.OFF) ready = TURNED_OFF;
            standDown(config, FrameGenerationMethod.DLSS, "");
        }
        return new GenerationStart(null, idle, true, generation, reflex, ready);
    }

    /**
     * Turns off in {@code config} all that asked for {@code part}, after a start that took the game down with
     * {@code running}, and takes FSR 3.1 next where that was FSR 4. The player may turn each on again; that start then
     * has no mark against it.
     */
    public static void standDown(ChimeraConfig config, FrameGenerationMethod part, String running) {
        if (config.frameGeneration().method() == part) config.setFrameGeneration(FrameGenerationMethod.OFF);
        if (part == FrameGenerationMethod.DLSS) {
            config.setReflex(ReflexMode.OFF);
            if (config.streamlineStart() == StreamlineStart.ON) config.setStreamlineStart(StreamlineStart.OFF);
            config.setStreamlineUse(StreamlineUse.NONE);
        } else if (Fsr.blamesFsr4(running)) {
            config.setFrameGenerationFsrVersion(FsrVersion.FSR3);
        }
    }
}
