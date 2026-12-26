// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A mark file held through the stretches where a crash would be a vendor library's, such as Streamline from its start
 * until its first present, and FSR while it loads and makes its pipelines. A session that finds the mark stands down.
 * The mark says what ran, for that session to name.
 */
public final class StartGuard {
    private final Path mark;
    private boolean held;
    /** What the mark says. */
    private String running = "";
    private String left = "";

    /** Guards with the file {@code mark}. */
    public StartGuard(Path mark) {
        this.mark = mark;
    }

    /** False when the last session left its mark; else leaves this session's. Either way the old mark goes. */
    public boolean begin() {
        try {
            if (Files.exists(mark)) {
                left = Files.readString(mark).strip();
                Files.delete(mark);
                return false;
            }
        } catch (IOException held) {
            // a mark that won't go reads as a crash again next time, and the setting is already off by then
            return false;
        }
        follow(true);
        return true;
    }

    /** What ran when the last session closed, once {@link #begin} has said it left its mark; else empty. */
    public String left() {
        return left;
    }

    /** Holds the mark, with what it last said, while {@code risky}; writes to disk only when that changes. */
    public void follow(boolean risky) {
        if (risky == held) return;
        if (risky) {
            hold(running);
            return;
        }
        held = false;
        try {
            Files.deleteIfExists(mark);
        } catch (IOException unwritable) {
            // with a mark that stays, the next start stands down
        }
    }

    /** Holds the mark, which says {@code running}, until {@link #follow} lets it go. */
    public void hold(String running) {
        held = true;
        this.running = running;
        try {
            Files.writeString(mark, running);
        } catch (IOException unwritable) {
            // without the mark a start that crashes repeats
        }
    }
}
