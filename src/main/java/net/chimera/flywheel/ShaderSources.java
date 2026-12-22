// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ResourceLocationException;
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
    /** Pack workers assemble stages side by side; two may read a file, to the same text. */
    private final Map<ResourceLocation, Source> sources = new ConcurrentHashMap<>();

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
     * @throws IllegalStateException when a file is missing, unreadable or names a file that cannot exist
     */
    void append(ResourceLocation file, Set<ResourceLocation> done, StringBuilder out) {
        append(file, null, done, out);
    }

    private void append(ResourceLocation file, ResourceLocation includer, Set<ResourceLocation> done,
            StringBuilder out) {
        if (!done.add(file)) return;
        Source source = sources.get(file);
        if (source == null) {
            source = load(file, includer);
            sources.put(file, source);
        }
        for (ResourceLocation include : source.includes) append(include, file, done, out);
        out.append("// ").append(file).append('\n').append(source.text).append('\n');
    }

    private Source load(ResourceLocation file, ResourceLocation includer) {
        try {
            String text = files.read(file);
            if (text == null) {
                throw new IllegalStateException("Flywheel shader " + file + " is missing"
                        + (includer == null ? "" : ", included by " + includer));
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
        } catch (IOException | ResourceLocationException e) {
            throw new IllegalStateException("Flywheel shader " + file + " could not be read", e);
        }
    }

    /** A location as shaders write it: {@code namespace:path}, or just a path in Flywheel's namespace. */
    static ResourceLocation location(String name) {
        int colon = name.indexOf(':');
        return ResourceLocation.fromNamespaceAndPath(colon > 0 ? name.substring(0, colon) : "flywheel",
                name.substring(colon + 1));
    }
}
