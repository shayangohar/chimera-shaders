// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.chimera.render.vertex.ChimeraVertexFormats;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which programs read the tangent of the family vertices they draw, from their prepared vertex stage. */
final class FamilyTangentReadersTest {
    private static final String FRAGMENT = """
            #version 120
            varying vec4 tint;
            void main() {
                gl_FragData[0] = tint;
            }
            """;

    @Test
    void readersAreFoundAfterIncludesAndConditionals(@TempDir Path root) throws IOException {
        Path shaders = root.resolve("shaders");
        Files.createDirectories(shaders.resolve("lib"));
        Files.writeString(shaders.resolve("lib/tangent.glsl"), "attribute vec4 at_tangent;\n");
        program(shaders, "gbuffers_block", """
                #include "/lib/tangent.glsl"
                """, "tint = at_tangent;");
        program(shaders, "gbuffers_entities", """
                #ifdef GENERATED_NORMALS
                attribute vec4 at_tangent;
                #endif
                """, """
                #ifdef GENERATED_NORMALS
                    tint = at_tangent;
                #endif
                """);
        program(shaders, "shadow", "", "");

        PackPlan plan = PackProbe.analyze(root).plan();
        var format = ChimeraVertexFormats.EXTENDED_ENTITY;
        assertTrue(PackPipelines.readsTangent(plan.program("gbuffers_block"), format), "an included declaration");
        assertFalse(PackPipelines.readsTangent(plan.program("gbuffers_entities"), format),
                "a declaration under an undefined macro");
        assertFalse(PackPipelines.readsTangent(plan.program("shadow"), format), "no declaration");
        assertFalse(PackPipelines.readsTangent(plan.program("gbuffers_block"), DefaultVertexFormat.NEW_ENTITY),
                "a host format carries no tangent");
    }

    private static void program(Path shaders, String name, String declarations, String body) throws IOException {
        Files.writeString(shaders.resolve(name + ".vsh"), """
                #version 120
                varying vec4 tint;
                %s
                void main() {
                    tint = gl_Color;
                    %s
                    gl_Position = ftransform();
                }
                """.formatted(declarations, body));
        Files.writeString(shaders.resolve(name + ".fsh"), FRAGMENT);
    }
}
