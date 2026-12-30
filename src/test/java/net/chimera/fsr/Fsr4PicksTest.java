// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.config.Upscaling;
import net.chimera.framegen.FrameGenerationMethod;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.ReflexMode;
import net.chimera.render.DriverRefusals;
import net.chimera.render.GraphicsCard;
import net.chimera.render.OptionalPart;
import net.chimera.upscale.UpscaleSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A Radeon that refused FSR 4 is asked again once the player picks it anew, whatever was picked before. */
final class Fsr4PicksTest {
    private static final GraphicsCard CARD = new GraphicsCard(0x1002, 0x7550, 100);
    private static final FrameGenerationSettings NO_FRAMES = FrameGenerationSettings.DEFAULT;

    @TempDir
    private Path folder;
    private OptionalPart part;
    private Fsr4Picks picks;

    /** A start with {@code upscaling} saved; whether the driver is asked. */
    private boolean start(UpscaleSettings upscaling, FrameGenerationSettings frames, boolean hardware) {
        part = new OptionalPart(new DriverRefusals(folder.resolve("fsr4.refused")), CARD);
        picks = new Fsr4Picks(part, hardware, upscaling, frames);
        return part.ask(false);
    }

    /** What a refusal leaves: the card is down from the asking on. */
    private void refuse(UpscaleSettings upscaling, FrameGenerationSettings frames, boolean hardware) {
        assertTrue(start(upscaling, frames, hardware));
        assertFalse(start(upscaling, frames, hardware));
        assertTrue(part.refuses());
    }

    private static UpscaleSettings fsr(FsrVersion version) {
        return upscaling(Upscaling.FSR, version, 0);
    }

    private static UpscaleSettings upscaling(Upscaling method, FsrVersion version, int sharpness) {
        return new UpscaleSettings(method, null, null, version, sharpness, null, 0, true, false);
    }

    /** On an RX 9000 Auto, the default, runs FSR 4 too, and still 4.1 is a pick of its own, and so is Auto after it. */
    @Test
    void anotherVersionIsAPickThoughBothRunFsr4() {
        for (FsrVersion saved : new FsrVersion[] {FsrVersion.AUTO, FsrVersion.FSR4}) {
            FsrVersion next = saved == FsrVersion.AUTO ? FsrVersion.FSR4 : FsrVersion.AUTO;
            refuse(fsr(saved), NO_FRAMES, true);
            picks.applied(fsr(next));
            assertFalse(part.refuses(), "from " + saved + " to " + next);
            assertTrue(start(fsr(next), NO_FRAMES, true));
            part.held();
        }
    }

    @Test
    void thereAndBackIsAPickToo() {
        refuse(fsr(FsrVersion.FSR4), NO_FRAMES, true);
        picks.applied(fsr(FsrVersion.FSR3));
        assertTrue(part.refuses(), "FSR 3.1 asks for nothing");
        picks.applied(fsr(FsrVersion.FSR4));
        assertTrue(start(fsr(FsrVersion.FSR4), NO_FRAMES, true));
    }

    /** Applying the page for anything else must not cost a card that crashed another launch. */
    @Test
    void anotherSettingIsNoPick() {
        refuse(fsr(FsrVersion.AUTO), NO_FRAMES, true);
        picks.applied(fsr(FsrVersion.AUTO));
        picks.applied(upscaling(Upscaling.FSR, FsrVersion.AUTO, 50));
        picks.applied(NO_FRAMES);
        assertTrue(part.refuses());
        assertFalse(start(fsr(FsrVersion.AUTO), NO_FRAMES, true));
    }

    @Test
    void autoIsNoPickOnACardWithoutTheHardware() {
        refuse(fsr(FsrVersion.FSR3), NO_FRAMES, false);
        picks.applied(fsr(FsrVersion.AUTO));
        assertTrue(part.refuses(), "it runs FSR 3.1 there");
        picks.applied(fsr(FsrVersion.FSR4));
        assertFalse(part.refuses());
    }

    @Test
    void frameGenerationPicksItToo() {
        refuse(upscaling(Upscaling.OFF, FsrVersion.AUTO, 0), NO_FRAMES, true);
        picks.applied(new FrameGenerationSettings(FrameGenerationMethod.FSR, 2, FsrVersion.FSR3, ReflexMode.OFF));
        assertTrue(part.refuses());
        picks.applied(new FrameGenerationSettings(FrameGenerationMethod.FSR, 2, FsrVersion.AUTO, ReflexMode.OFF));
        assertFalse(part.refuses());
        picks.applied(NO_FRAMES);
        assertTrue(part.refuses(), "off again before the restart, it is left alone");
    }
}
