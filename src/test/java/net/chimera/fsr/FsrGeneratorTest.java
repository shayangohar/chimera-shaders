// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import net.chimera.framegen.FrameInputs;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import java.io.IOException;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/**
 * A session of AMD's frame generation against a library that refuses any one of its calls: the game always gets a
 * swapchain it can use, the window never holds two, and everything AMD made is ended.
 */
final class FsrGeneratorTest {
    private static final FsrQueues QUEUES = new FsrQueues(new FsrQueues.Slot(0, 1), new FsrQueues.Slot(1, 0),
            new FsrQueues.Slot(1, 1));
    private static final FrameInputs.Camera CAMERA = new FrameInputs.Camera(null, null, null, null, 0, 0, 0, 0,
            new float[3], new float[3], new float[3], new float[3], 0.05F, 512, 1.2F, 1.78F, false);

    /** The game as FrameGeneration and VulkanMod drive the generator. */
    private static final class Session {
        final FakeAmd amd;
        final FsrGenerator generator;
        final List<String> marks = new ArrayList<>();
        /** What stopped generation, which stays off from there. */
        final List<String> refusals = new ArrayList<>();
        FsrVersion version = FsrVersion.AUTO;
        private long handle;

        Session(FakeAmd amd, FsrGenerator.Loader loader) {
            this.amd = amd;
            this.generator = new FsrGenerator(new FsrGenerator.Host(() -> amd, () -> version,
                    (part, tried) -> marks.add(part + " " + tried)), loader,
                    offered -> null, QUEUES);
        }

        Session(FakeAmd amd) {
            this(amd, game -> new FsrApi(amd, game.library()));
        }

        /** A new swapchain on an idle device, the old one ended after it, as VulkanMod does. */
        void swapchain(boolean wanted) {
            generator.waitIdle();
            long old = handle;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer out = stack.callocLong(1);
                boolean generates = wanted && refusals.isEmpty();
                assertEquals(VK_SUCCESS, generator.createSwapchain(VkSwapchainCreateInfoKHR.calloc(stack)
                        .imageFormat(VK_FORMAT_B8G8R8A8_UNORM).oldSwapchain(old), memAddress(out), generates));
                handle = out.get(0);
                if (generates && !generator.ready()) refusals.add(generator.refusal());
            }
            if (old != 0) generator.destroySwapchain(old);
        }

        void frames(int count, int width) {
            for (int frame = 0; frame < count; frame++) {
                generator.frameStart();
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    assertEquals(VK_SUCCESS, generator.acquire(handle, 0, 0, 0, stack.ncalloc(4, 1, 4)));
                }
                if (generator.ready() && refusals.isEmpty()) note(generator.inputs(7, inputs(width)));
                note(generator.beforePresent(generator.ready() && refusals.isEmpty() ? 1 : 0));
                assertEquals(VK_SUCCESS, generator.present(3, 0));
                note(generator.afterPresent());
            }
        }

        private void note(String refusal) {
            if (refusal != null) refusals.add(refusal);
        }

        /** Everything a player does to the window and the setting, then the game's end. */
        void play() {
            swapchain(true);
            frames(3, 1280);
            // another render size
            frames(3, 960);
            swapchain(true);
            frames(3, 960);
            swapchain(false);
            frames(2, 960);
            swapchain(true);
            frames(3, 960);
            generator.waitIdle();
            generator.destroySwapchain(handle);
        }

        private static FrameInputs inputs(int width) {
            return new FrameInputs(CAMERA, image(VK_FORMAT_R32_SFLOAT, width), image(VK_FORMAT_R16G16_SFLOAT, width),
                    image(VK_FORMAT_B8G8R8A8_UNORM, 1920), 8);
        }

        private static FrameInputs.Image image(int format, int width) {
            return new FrameInputs.Image(11, 0, 12, format, width, width * 9 / 16, 0);
        }

        void assertClean(String when) {
            assertEquals(List.of(), amd.faults, when);
            assertNull(amd.holder, when + ": the window is free");
            assertEquals(0, amd.contexts, when + ": AMD's contexts are ended");
        }
    }

    @Test
    void aSessionGeneratesAndEndsClean() {
        try (FakeAmd amd = new FakeAmd("3.1.7")) {
            Session session = new Session(amd);
            session.play();
            assertEquals(List.of(), session.refusals);
            assertEquals(12, amd.calls.stream().filter(call -> call.endsWith("generated frame")).count());
            assertEquals(3, amd.calls.stream().filter("amd swapchain"::equals).count());
            assertEquals(1, amd.calls.stream().filter("game swapchain"::equals).count());
            session.assertClean("a session");
        }
    }

    /**
     * The pack's final pass draws straight to the window unless the generator is ready, which turns on the swapchain
     * alone: a menu, a pause or a failure leaves it as it is until the next one is made.
     */
    @Test
    void theOutputIsTakenOnlyWhileTheWindowShowsGeneratedFrames() {
        try (FakeAmd amd = new FakeAmd("3.1.7")) {
            Session session = new Session(amd);
            session.swapchain(false);
            session.frames(2, 1280);
            assertFalse(session.generator.ready(), "ready and off");
            session.swapchain(true);
            assertTrue(session.generator.ready(), "before the first frame with inputs");
            session.frames(2, 1280);
            session.generator.stop();
            assertTrue(session.generator.ready(), "a pause, or a fullscreen change about to come");
            session.refusals.add("AMD's generator failed");
            session.frames(2, 1280);
            assertTrue(session.generator.ready(), "failed, but still on the window");
            session.swapchain(true);
            assertFalse(session.generator.ready(), "the failure's new swapchain is the game's own");
            session.frames(2, 1280);
            session.generator.waitIdle();
            session.generator.destroySwapchain(session.handle);
            session.assertClean("a session that failed");
        }
    }

    /**
     * Each call refused in turn. The one that can't be recovered is the question for AMD's own functions: its
     * swapchain is on the window by then and only one of them ends it. The start mark is on disk at that point.
     */
    @Test
    void anyRefusalLeavesTheGameASwapchain() {
        int calls;
        try (FakeAmd amd = new FakeAmd("3.1.7")) {
            new Session(amd).play();
            calls = amd.count;
        }
        assertTrue(calls > 40, "calls to refuse: " + calls);
        for (int refused = 0; refused < calls; refused++) {
            try (FakeAmd amd = new FakeAmd("3.1.7")) {
                amd.refuse = refused;
                Session session = new Session(amd);
                try {
                    session.play();
                } catch (AssertionError failure) {
                    assertTrue(amd.lastRefused == FsrSwapchain.FUNCTIONS, "call " + refused + ": " + failure);
                    assertEquals("swapchain 3.1.7", session.marks.getLast());
                    continue;
                }
                session.assertClean("call " + refused + " refused, " + amd.calls);
            }
        }
    }

    /** AMD's 3.1.7 won't say which swapchain runs, and nothing the log lacks may cost the player the frames. */
    @Test
    void theLogFailsNothing() {
        try (FakeAmd amd = new FakeAmd("3.1.7")) {
            amd.nameless = true;
            Session session = new Session(amd);
            session.play();
            assertEquals(List.of(), session.refusals);
            session.assertClean("a card without a name");
        }
    }

    /** AMD's refusal of FSR 4 costs the player only FSR 4. */
    @Test
    void aRefusedFsr4LeavesFsr3Running() {
        // the two lists of versions, then the swapchain
        for (int refused : new int[] {2, 4}) {
            try (FakeAmd amd = new FakeAmd("4.0.2", "3.1.6")) {
                amd.refuse = refused;
                Session session = new Session(amd);
                session.play();
                assertEquals(List.of(), session.refusals);
                assertTrue(session.generator.fsr4Unavailable().contains("failed"));
                assertTrue(session.marks.getLast().endsWith("3.1.6"), session.marks::toString);
                session.assertClean("FSR 4 refused at " + refused);
            }
        }
    }

    /** The mark names a version before AMD is called with it, as a crash comes from inside the call. */
    @Test
    void theMarkNamesWhatIsTried() {
        try (FakeAmd amd = new FakeAmd("4.0.2", "3.1.6")) {
            Session session = new Session(amd);
            session.swapchain(true);
            session.frames(1, 1280);
            assertEquals(List.of("swapchain library", "swapchain 4.0.2", "generator 4.0.2"), session.marks);
            assertEquals(List.of(false, false, true), session.marks.stream().map(Fsr::blamesFsr4).toList());
            session.version = FsrVersion.FSR3;
            session.swapchain(true);
            session.frames(1, 1280);
            assertEquals(List.of("swapchain 3.1.6", "generator 3.1.6"), session.marks.subList(3, 5));
            assertFalse(session.marks.subList(3, 5).stream().anyMatch(Fsr::blamesFsr4));
        }
    }

    /** Kept ready, AMD's library stays out of the game until the player turns it on, which needs no restart. */
    @Test
    void whatIsKeptReadyLoadsOnlyOnceWanted() {
        try (FakeAmd amd = new FakeAmd("3.1.7")) {
            List<String> loads = new ArrayList<>();
            Session session = new Session(amd, game -> {
                loads.add("AMD's library");
                return new FsrApi(amd, game.library());
            });
            session.swapchain(false);
            session.frames(5, 1280);
            // a resize
            session.swapchain(false);
            session.frames(5, 1280);
            assertEquals(List.of(), loads);
            assertEquals(List.of(), session.marks, "nothing of AMD's to blame a crash on");
            assertEquals(0, amd.count, "calls to AMD");
            session.play();
            assertEquals(List.of("AMD's library"), loads);
            assertEquals(List.of(), session.refusals);
            session.assertClean("a session that started with it off");
        }
    }

    @Test
    void aLibraryThatDoesNotLoadIsReported() {
        try (FakeAmd amd = new FakeAmd("3.1.7")) {
            Session session = new Session(amd, game -> {
                throw new IOException("no library");
            });
            session.play();
            assertEquals(List.of("no library"), session.refusals);
            session.assertClean("no library");
        }
    }

    /** A version that has yet to show frames is proven afresh. */
    @Test
    void aNewGeneratorHasItsOwnFirstFrames() {
        try (FakeAmd amd = new FakeAmd("3.1.7")) {
            Session session = new Session(amd);
            session.swapchain(true);
            session.frames(12, 1280);
            assertTrue(session.generator.showsGenerated());
            session.swapchain(true);
            session.frames(1, 1280);
            assertFalse(session.generator.showsGenerated());
            assertNotNull(session.generator.method());
        }
    }

    /** The reason names the card only where the card is known to be the reason. */
    @Test
    void theReasonForNoFsr4IsTheOneAtHand() {
        List<FsrApi.Version> three = List.of(new FsrApi.Version(1, "3.1.6"));
        List<FsrApi.Version> both = List.of(new FsrApi.Version(2, "4.0.2"), three.getFirst());
        assertTrue(FsrGenerator.fsr4Block(three, Fsr4Device.State.OTHER_CARD, List.of()).contains("needs a Radeon"));
        assertTrue(FsrGenerator.fsr4Block(three, Fsr4Device.State.READY, List.of()).contains("Windows 11"));
        assertTrue(FsrGenerator.fsr4Block(both, Fsr4Device.State.NOT_ASKED, List.of()).contains("restart"));
        assertNull(FsrGenerator.fsr4Block(both, Fsr4Device.State.READY, List.of()));
    }
}
