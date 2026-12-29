// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import net.chimera.fsr.Fsr;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When a crash is laid to a vendor's frame generation: a start in the game's own order, up to the frames it shows. */
final class GenerationMarkTest {
    @TempDir
    private Path folder;

    private Path file() {
        return folder.resolve("starting");
    }

    private GenerationMark begin() {
        StartGuard guard = new StartGuard(file());
        assertTrue(guard.begin());
        return new GenerationMark(guard);
    }

    private void marked(String running, String when) throws IOException {
        assertTrue(Files.exists(file()), when);
        assertEquals(running, Files.readString(file()), when);
    }

    private void unmarked(String when) {
        assertFalse(Files.exists(file()), when);
    }

    /** With Frame Generation off none of AMD's code has run by the time the mods load, so their crash isn't its own. */
    @Test
    void theModsLoadUnmarkedWhereAmdsIsOnlyKeptReady() throws IOException {
        GenerationMark mark = begin();
        marked("", "before the instance");
        mark.asks("the device");
        marked("the device", "a driver can die over the queues");
        mark.deviceMade(true);
        marked("the first present", "or over the first swapchain on that device");
        mark.swapchainMade(false);
        unmarked("the mods load");
        mark.presents(false);
        marked("the first present", "the device's first frame");
        assertFalse(mark.presented(true, false, false));
        unmarked("in the menu");
    }

    /** Turned on in the menu, AMD's part is marked from its library's load until its frames have shown. */
    @Test
    void whatIsTurnedOnLaterIsMarkedUntilItShows() throws IOException {
        GenerationMark mark = begin();
        mark.deviceMade(true);
        mark.swapchainMade(false);
        mark.presents(false);
        mark.presented(true, false, false);
        mark.starts("swapchain", "library");
        marked("swapchain library", "the library loads");
        mark.starts("swapchain", "3.1.7");
        mark.swapchainMade(true);
        marked("swapchain 3.1.7", "AMD's swapchain stands");
        mark.presents(false);
        mark.presented(true, false, false);
        unmarked("a menu's frames went through it");
        mark.starts("generator", "4.0.2");
        mark.presents(true);
        assertFalse(mark.presented(true, true, false));
        marked("generator 4.0.2", "no generated frame has shown");
        assertTrue(mark.presented(true, true, true), "the first ones");
        unmarked("they show");
        assertFalse(mark.presented(true, true, true), "only once");
        mark.starts("generator", "4.0.2");
        unmarked("a resize makes the same again");
    }

    @Test
    void withFrameGenerationOnTheMarkStaysThroughTheLoad() throws IOException {
        GenerationMark mark = begin();
        mark.asks("the device");
        mark.deviceMade(true);
        mark.starts("swapchain", "3.1.7");
        mark.swapchainMade(true);
        marked("swapchain 3.1.7", "AMD's threads run while the mods load");
        mark.presents(false);
        mark.presented(true, false, false);
        unmarked("the first present went through");
    }

    /** A driver that refused AMD's part has made the plain device, which is as for anyone else. */
    @Test
    void aRefusedPartLeavesNoMark() throws IOException {
        GenerationMark mark = begin();
        mark.asks(Fsr.DEVICE_MARK);
        marked(Fsr.DEVICE_MARK, "held through every attempt");
        mark.deviceMade(false);
        unmarked("the plain device stands");
    }

    /** AMD's swapchain that wasn't made leaves the game its own. */
    @Test
    void aFailedSwapchainLeavesNoMark() throws IOException {
        GenerationMark mark = begin();
        mark.deviceMade(true);
        mark.starts("swapchain", "3.1.7");
        marked("swapchain 3.1.7", "AMD is asked");
        mark.swapchainMade(false);
        unmarked("the mods load");
    }

    /** Streamline runs from its start, so its mark lasts until its first present, whatever is on. */
    @Test
    void streamlinesMarkLastsUntilItsFirstPresent() {
        GenerationMark mark = begin();
        mark.presents(false);
        assertTrue(Files.exists(file()));
        mark.presented(false, false, false);
        assertTrue(Files.exists(file()), "the window took no frame");
        mark.presented(true, false, false);
        unmarked("one went through");
    }

    @Test
    void aCrashIsTheVendorsBeforeItsFirstPresentAndItsFirstGeneratedFrame() {
        assertTrue(GenerationMark.risky(false, false, false), "nothing is presented yet");
        assertFalse(GenerationMark.risky(true, false, false), "in a menu, or with VSync on");
        assertTrue(GenerationMark.risky(true, true, false), "frames asked for, none shown yet");
        assertFalse(GenerationMark.risky(true, true, true), "frames generate");
    }
}
