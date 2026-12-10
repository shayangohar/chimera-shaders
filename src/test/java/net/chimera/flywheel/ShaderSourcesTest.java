// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

/** Shader files arrive with what they include ahead of them, each once. */
final class ShaderSourcesTest {
    private final Map<String, String> files = new HashMap<>();
    private final ShaderSources sources = new ShaderSources(location -> files.get(location.toString()));

    private String flat(String file, Set<ResourceLocation> done) {
        StringBuilder out = new StringBuilder();
        sources.append(ResourceLocation.parse(file), done, out);
        return out.toString();
    }

    @Test
    void includedFilesComeFirstAndOnce() {
        files.put("create:instance/rotating.vert", """
                #include "flywheel:util/quaternion.glsl"
                  #  include "create:util/axis.glsl" // why not
                void flw_instanceVertex() {}
                """);
        files.put("flywheel:util/quaternion.glsl", "vec4 quaternion();\n");
        files.put("create:util/axis.glsl", "#include \"util/quaternion.glsl\"\nvec3 axis();\n");
        files.put("flywheel:material/default.vert", "#include \"flywheel:util/quaternion.glsl\"\nvoid material() {}\n");

        Set<ResourceLocation> done = new HashSet<>();
        assertEquals("""
                // flywheel:util/quaternion.glsl
                vec4 quaternion();

                // create:util/axis.glsl

                vec3 axis();

                // create:instance/rotating.vert

                 // why not
                void flw_instanceVertex() {}

                """, flat("create:instance/rotating.vert", done));
        assertEquals("""
                // flywheel:material/default.vert

                void material() {}

                """, flat("flywheel:material/default.vert", done), "the stage already holds the quaternion file");
        assertEquals("", flat("create:util/axis.glsl", done));
    }

    @Test
    void aPathWithoutANamespaceIsFlywheels() {
        assertEquals(ResourceLocation.parse("flywheel:util/color.glsl"), ShaderSources.location("util/color.glsl"));
        assertEquals(ResourceLocation.parse("flywheel:util/color.glsl"), ShaderSources.location(":util/color.glsl"));
        assertEquals(ResourceLocation.parse("create:a.glsl"), ShaderSources.location("create:a.glsl"));
    }

    @Test
    void openGlsIndexNamesBecomeVulkans() {
        files.put("flywheel:material/lines.vert",
                "bool even = gl_VertexID % 2 == 0; int i = gl_InstanceID; my_gl_VertexID;\n");
        assertEquals("""
                // flywheel:material/lines.vert
                bool even = gl_VertexIndex % 2 == 0; int i = gl_InstanceIndex; my_gl_VertexID;

                """, flat("flywheel:material/lines.vert", new HashSet<>()));
    }

    @Test
    void aMissingFileNamesWhoIncludedIt() {
        files.put("create:instance/belt.vert", "#include \"create:util/gone.glsl\"\n");
        IllegalStateException missing = assertThrows(IllegalStateException.class,
                () -> flat("create:instance/belt.vert", new HashSet<>()));
        assertTrue(missing.getMessage().contains(
                "create:util/gone.glsl is missing, included by create:instance/belt.vert"), missing.getMessage());
        assertTrue(assertThrows(IllegalStateException.class, () -> flat("create:nowhere.vert", new HashSet<>()))
                .getMessage().endsWith("create:nowhere.vert is missing"));
    }

    @Test
    void aFileThatIncludesItselfIsRefused() {
        files.put("create:a.glsl", "#include \"create:b.glsl\"\n");
        files.put("create:b.glsl", "#include \"create:a.glsl\"\n");
        assertTrue(assertThrows(IllegalStateException.class, () -> flat("create:a.glsl", new HashSet<>()))
                .getMessage().contains("create:a.glsl includes itself"));
    }

    @Test
    void anUnreadableFileSaysSo() {
        ShaderSources broken = new ShaderSources(location -> {
            throw new IOException("disk");
        });
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> broken.append(ResourceLocation.parse("create:a.glsl"), new HashSet<>(), new StringBuilder()));
        assertTrue(failure.getMessage().contains("create:a.glsl could not be read"));
    }
}
