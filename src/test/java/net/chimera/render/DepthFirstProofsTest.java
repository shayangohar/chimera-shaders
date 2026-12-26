// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What passed on this driver is known at the next launch, and on no other driver. */
final class DepthFirstProofsTest {
    @TempDir
    private Path folder;

    private DepthFirstProofs open(String driver) {
        return new DepthFirstProofs(folder.resolve("chimera").resolve("depth-first.txt"), driver);
    }

    @Test
    void aProgramIsKnownAtTheNextLaunchOnTheSameDriver() throws IOException {
        DepthFirstProofs first = open("621.24");
        assertFalse(first.holds("a"));
        first.keep("a");
        first.keep("a");
        first.keep("b");
        DepthFirstProofs next = open("621.24");
        assertTrue(next.holds("a") && next.holds("b"));
        assertFalse(next.holds("c"));
        assertFalse(open("621.25").holds("a"), "another driver");
        try (Stream<Path> files = Files.list(folder.resolve("chimera"))) {
            assertEquals(1, files.count(), "no temporary file is left");
        }
    }

    @Test
    void aProgramThatFailsLaterIsForgotten() {
        DepthFirstProofs first = open("621.24");
        first.keep("a");
        first.keep("b");
        open("621.24").forget("a");
        DepthFirstProofs next = open("621.24");
        assertFalse(next.holds("a"));
        assertTrue(next.holds("b"));
    }

    @Test
    void aDamagedFileCostsOnlyWhatItLost() throws IOException {
        open("621.24").keep("a");
        Path file = folder.resolve("chimera").resolve("depth-first.txt");
        byte[] kept = Files.readAllBytes(file);
        Files.write(file, new byte[] {(byte) 0xC3, 0, '\n'});
        Files.write(file, kept, StandardOpenOption.APPEND);
        assertTrue(open("621.24").holds("a"));
        Files.write(file, List.of("not a proof"));
        DepthFirstProofs next = open("621.24");
        assertFalse(next.holds("a"));
        next.keep("b");
        assertTrue(open("621.24").holds("b"));
    }

    @Test
    void theOldestGoPastTheMost() {
        DepthFirstProofs proofs = open("621.24");
        for (int i = 0; i <= DepthFirstProofs.MOST; i++) proofs.keep("program " + i);
        assertFalse(proofs.holds("program 0"));
        assertTrue(proofs.holds("program 1") && proofs.holds("program " + DepthFirstProofs.MOST));
    }

    @Test
    void aFolderThatCannotBeWrittenIsNoFault() throws IOException {
        Files.writeString(folder.resolve("chimera"), "a file where the folder goes");
        DepthFirstProofs proofs = open("621.24");
        proofs.keep("a");
        assertTrue(proofs.holds("a"), "for this session");
    }
}
