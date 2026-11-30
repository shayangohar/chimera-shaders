// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import java.util.ArrayDeque;

/** The passes open in a frame, each named by its path from the frame's root. */
final class GpuPassStack {
    static final String ROOT = "frame";
    private final ArrayDeque<String> open = new ArrayDeque<>();

    GpuPassStack() {
        reset();
    }

    void reset() {
        open.clear();
        open.push(ROOT);
    }

    String current() {
        return open.peek();
    }

    String push(String name) {
        String path = open.peek() + "/" + name;
        open.push(path);
        return path;
    }

    /** Closes the innermost pass named {@code name} and any inside it; false when none is open. */
    boolean pop(String name) {
        String suffix = "/" + name;
        if (open.stream().noneMatch(path -> path.endsWith(suffix))) return false;
        String closed;
        do {
            closed = open.pop();
        } while (!closed.endsWith(suffix));
        return true;
    }
}
