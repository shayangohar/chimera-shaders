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

/** When a crash is laid to a vendor's frame generation: a game in its own order, up to the frames it shows. */
final class GenerationMarkTest {
    @TempDir
    private Path folder;

    private Path file() {
        return folder.resolve("starting");
    }

    private void marked(String running, String when) throws IOException {
        assertTrue(Files.exists(file()), when);
        assertEquals(running, Files.readString(file()), when);
    }

    private void unmarked(String when) {
        assertFalse(Files.exists(file()), when);
    }

    /** With AMD's off none of its code runs, so no crash is laid to it: not the mods' while they load, nor later. */
    @Test
    void nothingIsMarkedWhileAmdsIsOff() {
        GenerationMark mark = GenerationMark.idle(new StartGuard(file()));
        mark.swapchainMade(false);
        unmarked("the mods load");
        for (int frame = 0; frame < 3; frame++) {
            mark.presents(false);
            unmarked("a frame");
            assertFalse(mark.presented(true, false, false));
        }
        mark.swapchainMade(false);
        unmarked("a resize");
    }

    /** Turned on, AMD's is marked from its library's load until its frames have shown. */
    @Test
    void whatIsTurnedOnIsMarkedUntilItShows() throws IOException {
        GenerationMark mark = GenerationMark.idle(new StartGuard(file()));
        mark.swapchainMade(false);
        mark.presents(false);
        mark.presented(true, false, false);
        mark.starts("swapchain", "library");
        marked("swapchain library", "the library loads");
        mark.starts("swapchain", "3.1.7");
        mark.swapchainMade(true);
        marked("swapchain 3.1.7", "AMD's swapchain stands");
        mark.presents(false);
        marked("swapchain 3.1.7", "and has shown nothing");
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
    void withAmdsOnTheMarkStaysThroughTheLoad() throws IOException {
        GenerationMark mark = GenerationMark.idle(new StartGuard(file()));
        mark.starts("swapchain", "library");
        mark.starts("swapchain", "3.1.7");
        mark.swapchainMade(true);
        marked("swapchain 3.1.7", "AMD's threads run while the mods load");
        mark.presents(false);
        mark.presented(true, false, false);
        unmarked("the first present went through");
    }

    /** AMD's swapchain that wasn't made leaves the game its own, whose frames are nobody's. */
    @Test
    void aFailedSwapchainLeavesNoMark() throws IOException {
        GenerationMark mark = GenerationMark.idle(new StartGuard(file()));
        mark.starts("swapchain", "3.1.7");
        marked("swapchain 3.1.7", "AMD is asked");
        mark.swapchainMade(false);
        unmarked("the mods load");
        mark.presents(false);
        unmarked("the game's own frame");
    }

    /** Streamline runs from its start, so its mark lasts until its first present, whatever is on. */
    @Test
    void streamlinesMarkLastsUntilItsFirstPresent() {
        StartGuard guard = new StartGuard(file());
        assertTrue(guard.begin());
        GenerationMark mark = GenerationMark.held(guard);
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
