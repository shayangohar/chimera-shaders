// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.framegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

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
    /** The version each part runs now, and all that have shown themselves safe this session. */
    private final Map<String, String> parts = new HashMap<>();
    private final Set<String> proven = new HashSet<>();

    /** Guards with the file {@code mark}. */
    public StartGuard(Path mark) {
        this.mark = mark;
    }

    /** False when the last session left its mark; else leaves this session's. Either way the old mark goes. */
    public boolean begin() {
        if (crashed()) return false;
        follow(true);
        return true;
    }

    /** Whether the last session left its mark, which goes. */
    boolean crashed() {
        try {
            if (!Files.exists(mark)) return false;
            left = Files.readString(mark).strip();
            Files.delete(mark);
        } catch (IOException held) {
            // a mark that won't go reads as a crash again next time, and the setting is already off by then
        }
        return true;
    }

    /** Whether the mark is there to be found; a folder that can't be written has none. */
    boolean marked() {
        return Files.exists(mark);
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

    /** Holds the mark for {@code part}'s {@code version}, which is about to run; false where that is proven. */
    public boolean start(String part, String version) {
        String next = part + " " + version;
        parts.put(part, next);
        if (proven.contains(next)) return false;
        hold(next);
        return true;
    }

    /** What runs now is safe, and starts without a mark for the rest of the session. */
    public void prove() {
        proven.addAll(parts.values());
    }

    /** Holds the mark, which says {@code running}, until {@link #follow} lets it go. */
    public void hold(String running) {
        held = true;
        this.running = running;
        try {
            // through to the disk, as a driver can take Windows down with it
            Files.writeString(mark, running, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.SYNC);
        } catch (IOException unwritable) {
            // without the mark a start that crashes repeats
        }
    }
}
