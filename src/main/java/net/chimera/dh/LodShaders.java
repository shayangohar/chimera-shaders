// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads the LOD shaders from {@code assets/chimera/dh}. */
public final class LodShaders {
    private static final Pattern INCLUDE = Pattern.compile("(?m)^#include \"([^\"]+)\"$");

    private LodShaders() {
    }

    /** The file with what it includes in place. */
    public static String source(String name) {
        String text;
        try (InputStream stream = LodShaders.class.getResourceAsStream("/assets/chimera/dh/" + name)) {
            if (stream == null) throw new IllegalStateException("no shader " + name);
            text = new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return INCLUDE.matcher(text).replaceAll((MatchResult include) ->
                Matcher.quoteReplacement(source(include.group(1))));
    }
}
