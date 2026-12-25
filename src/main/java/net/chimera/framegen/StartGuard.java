// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A mark file held through the stretches where a crash would be a vendor library's, such as Streamline from its start
 * until its first present, and FSR while it loads and makes its pipelines. A session that finds the mark stands down.
 */
public final class StartGuard {
    private final Path mark;
    private boolean held;

    /** Guards with the file {@code mark}. */
    public StartGuard(Path mark) {
        this.mark = mark;
    }

    /** False when the last session left its mark; else leaves this session's. Either way the old mark goes. */
    public boolean begin() {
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
    public void follow(boolean risky) {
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
}
