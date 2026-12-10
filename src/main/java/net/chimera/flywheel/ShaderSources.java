// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.resources.ResourceLocation;

/**
 * Flywheel shader files by location. {@code flywheel:instance/posed.vert} is the file
 * {@code assets/flywheel/flywheel/instance/posed.vert}; a file names the files it needs with
 * {@code #include "namespace:path"}, and the namespace defaults to Flywheel's.
 */
final class ShaderSources {
    private static final Pattern INCLUDE = Pattern.compile("^[ \\t]*#[ \\t]*include[ \\t]+\"([^\"]*)\"",
            Pattern.MULTILINE);
    /** GL's names for what Vulkan GLSL calls gl_VertexIndex and gl_InstanceIndex. */
    private static final Pattern GL_INDEX = Pattern.compile("\\bgl_(Vertex|Instance)ID\\b");

    private final Files files;
    private final Map<ResourceLocation, Source> sources = new HashMap<>();
    private final Deque<ResourceLocation> open = new ArrayDeque<>();

    /** Where shader files come from. */
    interface Files {
        /** The file's text; null when there is no such file. */
        String read(ResourceLocation location) throws IOException;
    }

    /** A file without its include lines, and the files those named. */
    private record Source(String text, List<ResourceLocation> includes) {
    }

    ShaderSources(Files files) {
        this.files = files;
    }

    /**
     * Appends {@code file} after every file it includes, however deep. A file already in {@code done} is left
     * out, so one stage holds each file once.
     *
     * @throws IllegalStateException when a file is missing, unreadable or includes itself
     */
    void append(ResourceLocation file, Set<ResourceLocation> done, StringBuilder out) {
        if (open.contains(file)) throw new IllegalStateException("Flywheel shader " + file + " includes itself");
        if (!done.add(file)) return;
        Source source = sources.computeIfAbsent(file, this::load);
        open.push(file);
        try {
            for (ResourceLocation include : source.includes) append(include, done, out);
        } finally {
            open.pop();
        }
        out.append("// ").append(file).append('\n').append(source.text).append('\n');
    }

    private Source load(ResourceLocation file) {
        String text;
        try {
            text = files.read(file);
        } catch (IOException e) {
            throw new IllegalStateException("Flywheel shader " + file + " could not be read", e);
        }
        if (text == null) {
            throw new IllegalStateException("Flywheel shader " + file + " is missing"
                    + (open.isEmpty() ? "" : ", included by " + open.peek()));
        }
        List<ResourceLocation> includes = new ArrayList<>();
        Matcher include = INCLUDE.matcher(text);
        StringBuilder rest = new StringBuilder();
        while (include.find()) {
            includes.add(location(include.group(1)));
            include.appendReplacement(rest, "");
        }
        include.appendTail(rest);
        return new Source(GL_INDEX.matcher(rest).replaceAll("gl_$1Index"), includes);
    }

    /** A location as shaders write it: {@code namespace:path}, or just a path in Flywheel's namespace. */
    static ResourceLocation location(String name) {
        int colon = name.indexOf(':');
        return ResourceLocation.fromNamespaceAndPath(colon > 0 ? name.substring(0, colon) : "flywheel",
                name.substring(colon + 1));
    }
}
