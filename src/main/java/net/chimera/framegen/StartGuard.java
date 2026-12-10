// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A mark file held through the stretches where a crash would be Streamline's: from its start until its first
 * present, and from the first ask for generated frames until one shows. A session that finds the mark knows the
 * last one died in such a stretch, and stands down. Outside them a crash is someone else's, and leaves no mark.
 */
final class StartGuard {
    static final String MARK = "frame-generation.starting";

    private final Path mark;
    private boolean held;

    StartGuard(Path folder) {
        this.mark = folder.resolve(MARK);
    }

    /** False when the last session left its mark; else leaves this session's. Either way the old mark goes. */
    boolean begin() {
        try {
            if (Files.deleteIfExists(mark)) return false;
        } catch (IOException held) {
            // a mark that won't go reads as a crash again next time, and the setting is already off by then
            return false;
        }
        follow(true);
        return true;
    }

    /** Holds the mark while {@code risky}, and writes to disk only when that changes. */
    void follow(boolean risky) {
        if (risky == held) return;
        held = risky;
        try {
            if (risky) {
                Files.createFile(mark);
            } else {
                Files.deleteIfExists(mark);
            }
        } catch (IOException unwritable) {
            // without the mark a start that crashes repeats; with one that stays, the next start stands down
        }
    }

    boolean held() {
        return held;
    }
}
