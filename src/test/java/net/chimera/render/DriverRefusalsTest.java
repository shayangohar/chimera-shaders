// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/** What is remembered of a card and its driver between starts. */
final class DriverRefusalsTest {
    private static final GraphicsCard RADEON = new GraphicsCard(0x1002, 0x7550, 0x80017B);
    private static final GraphicsCard INTEGRATED = new GraphicsCard(0x1002, 0x13C0, 0x80017B);

    @TempDir
    private Path folder;

    private DriverRefusals refusals() {
        return new DriverRefusals(folder.resolve("fsr").resolve("part.refused"));
    }

    @Test
    void aCardReadsBackAsItWasWritten() {
        // Intel's and NVIDIA's driver numbers use the top bit
        for (GraphicsCard card : new GraphicsCard[] {RADEON, new GraphicsCard(0x10DE, 0x2C02, 0x9B460000), INTEGRATED,
                new GraphicsCard(-1, 0, -1)}) {
            assertEquals(card, GraphicsCard.parse(card.toString()));
        }
        for (String nonsense : new String[] {"", "RTX 5080", "1002:7550:80017b", "zzzzzzzz:00007550:0080017b",
                RADEON + ":1"}) {
            assertNull(GraphicsCard.parse(nonsense), nonsense);
        }
    }

    /** Another card is asked, and so is this one with another driver, forwards or back. */
    @Test
    void aRefusalIsTheCardsAndItsDrivers() {
        assertTrue(refusals().add(RADEON));
        assertTrue(refusals().holds(RADEON));
        assertFalse(refusals().holds(INTEGRATED));
        GraphicsCard updated = new GraphicsCard(RADEON.vendor(), RADEON.device(), RADEON.driver() + 1);
        assertFalse(refusals().holds(updated), "an updated driver");
        refusals().add(updated);
        refusals().remove(updated);
        assertTrue(refusals().holds(RADEON), "rolled back to the one that refused");
    }

    @Test
    void twoCardsAreKeptApart() {
        refusals().add(RADEON);
        refusals().add(INTEGRATED);
        assertTrue(refusals().holds(RADEON) && refusals().holds(INTEGRATED));
        refusals().remove(RADEON);
        assertFalse(refusals().holds(RADEON));
        assertTrue(refusals().holds(INTEGRATED));
        refusals().remove(INTEGRATED);
        assertFalse(Files.exists(folder.resolve("fsr").resolve("part.refused")), "nothing to remember leaves no file");
    }

    @Test
    void nonsenseIsPassedOver() throws IOException {
        Path file = Files.createDirectories(folder.resolve("fsr")).resolve("part.refused");
        String text = "\u00ff\u0000 garbage\n" + RADEON + "\n1002:7550\n\n";
        Files.write(file, text.getBytes(StandardCharsets.ISO_8859_1));
        assertTrue(refusals().holds(RADEON));
        assertFalse(refusals().holds(INTEGRATED));
        refusals().remove(RADEON);
        assertFalse(Files.exists(file));
    }

    /** The file can't grow without end, and the newest are the ones a PC still has. */
    @Test
    void onlyTheNewestAreKept() {
        for (int driver = 0; driver < 100; driver++) refusals().add(new GraphicsCard(0x1002, 0x7550, driver));
        assertTrue(refusals().holds(new GraphicsCard(0x1002, 0x7550, 99)));
        assertFalse(refusals().holds(new GraphicsCard(0x1002, 0x7550, 0)));
    }

    /** Windows won't delete a file that a virus scanner has open; empty, it must hold no one all the same. */
    @Test
    void aFileThatCantBeDeletedIsEmptied() throws IOException {
        refusals().add(RADEON);
        Path file = folder.resolve("fsr").resolve("part.refused");
        try (InputStream open = new FileInputStream(file.toFile())) {
            assertTrue(open.read() >= 0);
            assertTrue(refusals().remove(RADEON));
            assertFalse(refusals().holds(RADEON));
        }
        assertTrue(refusals().add(RADEON) && refusals().remove(RADEON));
        assertFalse(Files.exists(file), "gone with the next good start");
    }

    /** What can't be taken back is known, to be tried again and logged. */
    @Test
    void aCardThatStaysIsReported() throws IOException {
        refusals().add(RADEON);
        Path file = folder.resolve("fsr").resolve("part.refused");
        assertTrue(file.toFile().setReadOnly());
        try {
            assumeFalse(Files.isWritable(file), "an administrator writes anywhere");
            assertFalse(refusals().remove(RADEON));
            assertTrue(refusals().holds(RADEON));
        } finally {
            assertTrue(file.toFile().setWritable(true));
        }
        assertTrue(refusals().remove(RADEON));
    }

    /** A folder that can't be written says so, as a crash would then come at every start. */
    @Test
    void anUnwritableFileIsReported() throws IOException {
        Files.writeString(folder.resolve("fsr"), "a file where the folder should be");
        assertFalse(refusals().add(RADEON));
        assertFalse(refusals().holds(RADEON));
        refusals().remove(RADEON);
    }
}
