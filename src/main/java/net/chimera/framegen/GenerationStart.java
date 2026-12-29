// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.config.ChimeraConfig;
import net.chimera.fsr.Fsr;
import net.chimera.fsr.FsrVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.function.Function;

/**
 * Whose part for frame generation the game starts with, settled once from the saved settings: {@code part} with its
 * {@code mark} held, or OFF and none. The rest are for the player, on what a start that closed the game has turned off:
 * Frame Generation, Reflex, and keeping them ready, each null where it was off already.
 */
public record GenerationStart(FrameGenerationMethod part, GenerationMark mark, String turnedOff,
                              String reflexTurnedOff, String readyTurnedOff) {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final GenerationStart NOTHING = new GenerationStart(FrameGenerationMethod.OFF, null, null, null, null);
    private static final String TURNED_OFF = "Turned off: the game closed unexpectedly while it started.";

    /**
     * What {@code config} asks for, unless {@code block} has something against it, whose mark goes in the folder that
     * {@code folder} names; nothing, with all that asked for it turned off, after a start of it that closed the game.
     */
    public static GenerationStart of(ChimeraConfig config, Function<FrameGenerationMethod, String> block,
            Function<FrameGenerationMethod, Path> folder) {
        FrameGenerationSettings saved = config.frameGeneration();
        FrameGenerationMethod ready = config.frameGenerationReady();
        FrameGenerationMethod part = saved.starts(ready);
        if (part == FrameGenerationMethod.OFF) return NOTHING;
        boolean amds = part == FrameGenerationMethod.FSR;
        String name = amds ? "AMD FSR Frame Generation" : "Streamline";
        String blocked = block.apply(part);
        if (blocked != null) {
            // nothing was tried: the page asks again, as the libraries may arrive this session
            LOGGER.warn("[chimera] {} not started: {}", name, blocked);
            return NOTHING;
        }
        StartGuard guard = new StartGuard(folder.apply(part).resolve("frame-generation.starting"));
        if (guard.begin()) {
            if (saved.starts(FrameGenerationMethod.OFF) != part) LOGGER.info("[chimera] {} kept ready", name);
            return new GenerationStart(part, new GenerationMark(guard), null, null, null);
        }
        LOGGER.warn("[chimera] {} turned off: the game closed while it started, running '{}'", name, guard.left());
        standDown(config, part, guard.left());
        String why = amds ? Fsr.closedOn(guard.left()) : TURNED_OFF;
        return new GenerationStart(FrameGenerationMethod.OFF, null, saved.enabled() ? why : null,
                !amds && saved.reflex() != ReflexMode.OFF ? why : null, ready == part ? why : null);
    }

    /** Whether the last game was closed by what it started with. */
    boolean plain() {
        return turnedOff != null || reflexTurnedOff != null || readyTurnedOff != null;
    }

    /**
     * Turns off in {@code config} all that asked for {@code part}, after a start that took the game down with
     * {@code running}, and takes FSR 3.1 next where that was FSR 4. The player may turn each on again; that start then
     * has no mark against it.
     */
    public static void standDown(ChimeraConfig config, FrameGenerationMethod part, String running) {
        config.setFrameGeneration(FrameGenerationMethod.OFF);
        if (config.frameGenerationReady() == part) config.setFrameGenerationReady(FrameGenerationMethod.OFF);
        if (part == FrameGenerationMethod.DLSS) {
            config.setReflex(ReflexMode.OFF);
        } else if (Fsr.blamesFsr4(running)) {
            config.setFrameGenerationFsrVersion(FsrVersion.FSR3);
        }
    }
}
