// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The cards whose driver refused one optional part of the device, or closed the game over it, a line each in a file.
 * A card goes in before its driver is asked and comes out once that went well, so a crash needs nothing to notice it.
 */
public final class DriverRefusals {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    /** With their drivers, more cards than a PC meets. */
    private static final int MOST = 16;

    private final Path file;

    public DriverRefusals(Path file) {
        this.file = file;
    }

    public boolean holds(GraphicsCard card) {
        return read().contains(card);
    }

    /** Puts {@code card} in; false where it can't be written, so that a crash would leave no trace. */
    boolean add(GraphicsCard card) {
        Set<GraphicsCard> cards = read();
        cards.remove(card);
        cards.add(card);
        return write(cards);
    }

    /** Takes {@code card} out; false where it stays, and a good driver would pass for one that refused. */
    boolean remove(GraphicsCard card) {
        try {
            Set<GraphicsCard> cards = cards();
            if (!cards.remove(card) || write(cards)) return true;
        } catch (IOException held) {
            // another program has it open, and it may name the card
        }
        LOGGER.warn("[chimera] {} can't be written: unless it is deleted, the next start takes the graphics driver for"
                + " one that refused", this);
        return false;
    }

    /** As {@link #cards}, and none where the file can't be read. */
    private Set<GraphicsCard> read() {
        try {
            return cards();
        } catch (IOException unreadable) {
            return new LinkedHashSet<>();
        }
    }

    /** The cards, the oldest first; a line that names none is passed over. */
    private Set<GraphicsCard> cards() throws IOException {
        if (Files.notExists(file)) return new LinkedHashSet<>();
        // a charset that has a character for every byte, as anything may be in there
        return Files.readAllLines(file, StandardCharsets.ISO_8859_1).stream().map(GraphicsCard::parse)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private boolean write(Set<GraphicsCard> cards) {
        try {
            if (cards.isEmpty() && !Files.exists(file)) return true;
            Files.createDirectories(file.getParent());
            // through to the disk, as a driver can take Windows down with it
            Files.write(file, cards.stream().skip(Math.max(0, cards.size() - MOST)).map(GraphicsCard::toString)
                    .toList(), StandardCharsets.ISO_8859_1, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.SYNC);
        } catch (IOException unwritable) {
            return false;
        }
        if (cards.isEmpty()) deleteEmpty();
        return true;
    }

    private void deleteEmpty() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException held) {
            // another program has it open; empty, it holds nothing against anyone
        }
    }

    /** The file's name, for the log. */
    @Override
    public String toString() {
        return file.getParent().getFileName() + "/" + file.getFileName();
    }
}
