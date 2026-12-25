// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack.options;

import java.util.ArrayDeque;
import java.util.Deque;

/** Where an {@code #include} leads, as a path from the pack's shaders folder that starts with a slash. */
public final class IncludePath {
    private IncludePath() {}

    /**
     * The path {@code argument} names from the file {@code from}. Quotes are optional, as in Iris; a leading slash
     * starts at the shaders folder, anything else beside the including file.
     */
    public static String resolve(String from, String argument) {
        String target = argument.trim();
        if (target.startsWith("\"")) target = target.substring(1);
        if (target.endsWith("\"")) target = target.substring(0, target.length() - 1);
        String base = target.startsWith("/") ? "" : from.substring(0, from.lastIndexOf('/'));
        return normalize(base + "/" + target);
    }

    /** Collapses {@code .} and {@code ..} segments; a {@code ..} at the shaders root stays there, as in Iris. */
    private static String normalize(String path) {
        Deque<String> segments = new ArrayDeque<>();
        for (String segment : path.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) continue;
            if (segment.equals("..")) {
                if (!segments.isEmpty()) segments.removeLast();
            } else {
                segments.addLast(segment);
            }
        }
        return "/" + String.join("/", segments);
    }
}
