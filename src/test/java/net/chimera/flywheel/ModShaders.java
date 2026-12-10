// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import net.minecraft.resources.ResourceLocation;

/**
 * Shader files as the game would find them: Chimera's own from the classpath, and mods' from jars named on the
 * command line, later jars over earlier ones as with resource packs. A jar's bundled Flywheel is read too.
 */
final class ModShaders implements ShaderSources.Files {
    private final Map<String, String> files = new HashMap<>();

    /** Adds every Flywheel shader in the jar and in any Flywheel jar it bundles. */
    ModShaders add(InputStream jar) throws IOException {
        ZipInputStream zip = new ZipInputStream(jar);
        for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
            String name = entry.getName();
            if (name.startsWith("META-INF/jarjar/flywheel-") && name.endsWith(".jar")) add(zip);
            String[] parts = name.split("/", 4);
            if (parts.length == 4 && parts[0].equals("assets") && parts[2].equals("flywheel") && !entry.isDirectory()) {
                files.put(parts[1] + ":" + parts[3], new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return this;
    }

    ModShaders put(String location, String text) {
        files.put(location, text);
        return this;
    }

    /** Every file held whose path starts with {@code folder}, as locations. */
    List<ResourceLocation> in(String namespace, String folder) {
        return files.keySet().stream().filter(name -> name.startsWith(namespace + ":" + folder)).sorted()
                .map(ResourceLocation::parse).toList();
    }

    @Override
    public String read(ResourceLocation location) throws IOException {
        String held = files.get(location.toString());
        if (held != null) return held;
        String path = "assets/" + location.getNamespace() + "/flywheel/" + location.getPath();
        try (InputStream resource = ModShaders.class.getClassLoader().getResourceAsStream(path)) {
            return resource == null ? null : new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
