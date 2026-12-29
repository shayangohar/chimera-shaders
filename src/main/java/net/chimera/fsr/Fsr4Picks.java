// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.config.Upscaling;
import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.render.OptionalPart;
import net.chimera.upscale.UpscaleSettings;

/**
 * Which of the player's settings run FSR 4, on a card with {@code hardware} for it or not, told to its part of the
 * device. Another method or version is a pick of its own even where the last ran FSR 4 too, as from Auto to 4.1.
 */
final class Fsr4Picks {
    private static final String UPSCALING = "upscaling";
    private static final String FRAMES = "frame generation";

    private final OptionalPart part;
    private final boolean hardware;
    private UpscaleSettings upscaling;
    private FrameGenerationSettings frames;

    /** With the settings the game starts with. */
    Fsr4Picks(OptionalPart part, boolean hardware, UpscaleSettings upscaling, FrameGenerationSettings frames) {
        this.part = part;
        this.hardware = hardware;
        this.upscaling = upscaling;
        this.frames = frames;
        part.wanted(UPSCALING, runs(upscaling, hardware));
        part.wanted(FRAMES, runs(frames, hardware));
    }

    void applied(UpscaleSettings next) {
        boolean another = next.method() != upscaling.method() || next.fsrVersion() != upscaling.fsrVersion();
        if (another) part.picked(UPSCALING, runs(next, hardware));
        upscaling = next;
    }

    void applied(FrameGenerationSettings next) {
        boolean another = next.method() != frames.method() || next.fsrVersion() != frames.fsrVersion();
        if (another) part.picked(FRAMES, runs(next, hardware));
        frames = next;
    }

    static boolean runs(UpscaleSettings saved, boolean hardware) {
        return saved.method() == Upscaling.FSR && saved.fsrVersion().on(hardware) == FsrVersion.FSR4;
    }

    static boolean runs(FrameGenerationSettings saved, boolean hardware) {
        return saved.method() == FrameGenerationMethod.FSR && saved.fsrVersion().on(hardware) == FsrVersion.FSR4;
    }
}
