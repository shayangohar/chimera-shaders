// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDeviceCreateInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
import static org.lwjgl.vulkan.VK10.VK_ERROR_FEATURE_NOT_PRESENT;
import static org.lwjgl.vulkan.VK10.VK_ERROR_INITIALIZATION_FAILED;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/** Starts one after another, on drivers that refuse a part of the device or close the game over it. */
final class OptionalPartTest {
    private static final GraphicsCard CARD = new GraphicsCard(0x1002, 0x7550, 100);
    private static final String QUEUES = "queues";
    private static final String FEATURES = "features";

    /** The game's process, closed by its driver. */
    private static final class Closed extends RuntimeException {}

    /** What a driver does with a device that has these parts. */
    private interface Driver {
        int create(Set<String> parts);
    }

    @TempDir
    private Path folder;
    /** What each vkCreateDevice call of the last start asked for. */
    private final List<String> calls = new ArrayList<>();

    /** The parts of one start, as the game puts them on its request. */
    private final class Start {
        final Set<String> request = new TreeSet<>();
        final OptionalPart queues;
        final OptionalPart features;
        boolean closed;

        Start(GraphicsCard card, Driver driver, String... wanted) {
            queues = new OptionalPart(new DriverRefusals(folder.resolve(QUEUES)), card);
            features = new OptionalPart(new DriverRefusals(folder.resolve(FEATURES)), card);
            for (String part : wanted) (part.equals(QUEUES) ? queues : features).wanted("saved", true);
            calls.clear();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                DeviceRequest.create(VkDeviceCreateInfo.calloc(stack).sType$Default(),
                        List.of(part(QUEUES, queues), part(FEATURES, features)), () -> {
                            calls.add(String.join("+", request));
                            return driver.create(request);
                        });
            } catch (Closed crash) {
                closed = true;
            }
        }

        private DeviceRequest.Part part(String name, OptionalPart part) {
            return new DeviceRequest.Part() {
                @Override
                public boolean add() {
                    return part.ask(false) && request.add(name);
                }

                @Override
                public void refused(int result) {
                    request.remove(name);
                    part.refused();
                }

                @Override
                public void settled(boolean blamed) {
                    if (part.on()) part.held();
                    else if (!blamed) part.cleared();
                }
            };
        }
    }

    private static Driver refuses(String part) {
        return parts -> parts.contains(part) ? VK_ERROR_FEATURE_NOT_PRESENT : VK_SUCCESS;
    }

    private static Driver diesOver(String part) {
        return parts -> {
            if (parts.contains(part)) throw new Closed();
            return VK_SUCCESS;
        };
    }

    private void leavesNothingBehind() {
        assertFalse(Files.exists(folder.resolve(QUEUES)) || Files.exists(folder.resolve(FEATURES)));
    }

    @Test
    void aGoodDriverIsAskedForEverythingAtEveryStart() {
        for (int launch = 0; launch < 3; launch++) {
            Start start = new Start(CARD, parts -> VK_SUCCESS);
            assertTrue(start.queues.on() && start.features.on());
            assertEquals(List.of("features+queues"), calls);
            leavesNothingBehind();
        }
    }

    /** The refusal costs a call once, and the other part stays. */
    @Test
    void aRefusedPartIsNotAskedForAgain() {
        Start first = new Start(CARD, refuses(FEATURES));
        assertEquals(List.of("features+queues", QUEUES), calls);
        assertTrue(first.queues.on() && first.features.refuses());
        Start second = new Start(CARD, refuses(FEATURES));
        assertEquals(List.of(QUEUES), calls);
        assertTrue(second.queues.on() && second.features.refuses());
    }

    /** The features come off first, for nothing where the queues are the trouble; the next start finds out. */
    @Test
    void whatCameOffForNothingIsAskedForAlone() {
        Start first = new Start(CARD, refuses(QUEUES));
        assertEquals(List.of("features+queues", QUEUES, ""), calls);
        assertTrue(first.queues.refuses());
        assertFalse(first.features.on() || first.features.refuses(), "a restart away");
        Start second = new Start(CARD, refuses(QUEUES));
        assertEquals(List.of(FEATURES), calls);
        assertTrue(second.features.on() && second.queues.refuses());
    }

    /** A driver that a part breaks fails the game's own request as well, but only in that one start. */
    @Test
    void aDriverBrokenByAPartIsBrokenOnce() {
        for (int answer : new int[]{VK_ERROR_DEVICE_LOST, VK_ERROR_INITIALIZATION_FAILED}) {
            GraphicsCard card = new GraphicsCard(0x1002, 0x7550, 200 - answer);
            boolean[] broken = new boolean[1];
            Driver driver = parts -> {
                broken[0] |= parts.contains(FEATURES);
                return broken[0] ? answer : VK_SUCCESS;
            };
            new Start(card, driver, FEATURES);
            assertEquals("", calls.getLast());
            broken[0] = false;
            Start next = new Start(card, driver, FEATURES);
            assertEquals(List.of(""), calls);
            assertTrue(!broken[0] && next.features.refuses(), "which the player can undo, unlike a game that is shut");
        }
    }

    @Test
    void aDriverClosesTheGameOnce() {
        for (String part : List.of(QUEUES, FEATURES)) {
            assertTrue(new Start(CARD, diesOver(part)).closed);
            for (int launch = 0; launch < 3; launch++) {
                Start next = new Start(CARD, diesOver(part), QUEUES, FEATURES);
                assertFalse(next.closed, "with " + part + " picked in the settings too");
                assertEquals(List.of(""), calls);
                assertTrue(next.queues.refuses() && next.features.refuses(), "either may have done it");
            }
            new DriverRefusals(folder.resolve(QUEUES)).remove(CARD);
            new DriverRefusals(folder.resolve(FEATURES)).remove(CARD);
        }
    }

    /** Refusing one part and then dying over the other is one launch too. */
    @Test
    void aDriverThatRefusesAndThenDiesClosesTheGameOnce() {
        Driver driver = parts -> {
            if (parts.contains(FEATURES)) return VK_ERROR_FEATURE_NOT_PRESENT;
            if (parts.contains(QUEUES)) throw new Closed();
            return VK_SUCCESS;
        };
        assertTrue(new Start(CARD, driver).closed);
        assertFalse(new Start(CARD, driver).closed);
        assertEquals(List.of(""), calls);
    }

    /** A swap of the card or an update of its driver starts afresh, and a swap back remembers. */
    @Test
    void anotherCardIsAsked() {
        new Start(CARD, diesOver(FEATURES));
        GraphicsCard other = new GraphicsCard(0x1002, 0x744C, 100);
        GraphicsCard updated = new GraphicsCard(0x1002, 0x7550, 101);
        for (GraphicsCard next : List.of(other, updated)) {
            assertTrue(new Start(next, parts -> VK_SUCCESS).features.on(), next.toString());
        }
        assertTrue(new Start(CARD, diesOver(FEATURES)).features.refuses());
    }

    /** Killed while it starts, the game looks as if the driver had closed it; picking the feature brings it back. */
    @Test
    void pickingItAnewAsksOnceMore() {
        new Start(CARD, diesOver(FEATURES));
        Start settings = new Start(CARD, parts -> VK_SUCCESS, FEATURES);
        assertTrue(settings.features.refuses());
        settings.features.wanted("saved", false);
        assertTrue(settings.features.refuses(), "turning it off asks for nothing");
        settings.features.wanted("saved", true);
        assertFalse(settings.features.refuses() || settings.features.on(), "a restart away");
        assertTrue(new Start(CARD, parts -> VK_SUCCESS, FEATURES).features.on());
        leavesQueuesRefused();
    }

    private void leavesQueuesRefused() {
        assertTrue(new DriverRefusals(folder.resolve(QUEUES)).holds(CARD), "which nobody picked");
        assertFalse(new DriverRefusals(folder.resolve(FEATURES)).holds(CARD));
    }

    /** Picked anew on a driver that still dies over it, it closes the game once more, and not a second time. */
    @Test
    void pickingItAnewCostsOneLaunchAtMost() {
        new Start(CARD, diesOver(FEATURES));
        Start settings = new Start(CARD, diesOver(FEATURES));
        settings.features.wanted("saved", true);
        assertTrue(new Start(CARD, diesOver(FEATURES), FEATURES).closed);
        assertFalse(new Start(CARD, diesOver(FEATURES), FEATURES).closed);
    }

    /** The driver first meets a queue on a swapchain and at a present, where it can still close the game. */
    @Test
    void aCrashOverItsFirstUseIsRememberedToo() {
        OptionalPart part = new Start(CARD, parts -> VK_SUCCESS).queues;
        assertTrue(new Start(CARD, parts -> VK_SUCCESS).queues.on(), "between the two nothing is held against it");
        part.watch();
        assertTrue(new Start(CARD, parts -> VK_SUCCESS).queues.refuses());
        part.held();
        assertTrue(new Start(CARD, parts -> VK_SUCCESS).queues.on());
    }

    @Test
    void aChangeOfMindAsksForNothing() {
        new Start(CARD, diesOver(FEATURES));
        Start settings = new Start(CARD, diesOver(FEATURES));
        settings.features.wanted("one setting", true);
        settings.features.wanted("another", true);
        settings.features.wanted("one setting", false);
        assertFalse(settings.features.refuses(), "one still wants it");
        settings.features.wanted("another", false);
        assertTrue(settings.features.refuses());
        assertFalse(new Start(CARD, diesOver(FEATURES)).closed);
    }

    /** Where a crash can't be written down, only a player who wants the part is asked for, as before this existed. */
    @Test
    void anUnwritableFolderAsksOnlyForWhatIsWanted() throws IOException {
        Path file = Files.writeString(folder.resolve("a file"), "");
        DriverRefusals nowhere = new DriverRefusals(file.resolve("part"));
        OptionalPart unwanted = new OptionalPart(nowhere, CARD);
        assertFalse(unwanted.ask(false));
        assertFalse(unwanted.refuses(), "picked, it is a restart away");
        OptionalPart wanted = new OptionalPart(nowhere, CARD);
        wanted.wanted("saved", true);
        assertTrue(wanted.ask(false));
        assertTrue(wanted.on());
    }

    /** After a crash the next game is as plain as it can be: only what the player has on is asked for. */
    @Test
    void aPlainStartAsksOnlyForWhatIsWanted() {
        OptionalPart unwanted = new OptionalPart(new DriverRefusals(folder.resolve(FEATURES)), CARD);
        assertFalse(unwanted.ask(true));
        assertFalse(unwanted.refuses(), "it is a restart away");
        leavesNothingBehind();
        OptionalPart wanted = new OptionalPart(new DriverRefusals(folder.resolve(FEATURES)), CARD);
        wanted.wanted("saved", true);
        assertTrue(wanted.ask(true));
        wanted.held();
        leavesNothingBehind();
    }

    /** A second game of the same instance meets the first in the middle of its start, and disturbs nothing. */
    @Test
    void aSecondGameLeavesTheFirstOnesLine() {
        OptionalPart first = new OptionalPart(new DriverRefusals(folder.resolve(FEATURES)), CARD);
        assertTrue(first.ask(false));
        Start second = new Start(CARD, parts -> VK_SUCCESS);
        assertTrue(second.features.refuses() && second.queues.on());
        first.held();
        assertTrue(new Start(CARD, parts -> VK_SUCCESS).features.on());
    }
}
