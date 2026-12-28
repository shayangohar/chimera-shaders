// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.testing.HeadlessVulkan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static net.chimera.shaderpack.LodProgramsTest.FRAGMENT;
import static net.chimera.shaderpack.LodProgramsTest.VERTEX;
import static net.chimera.shaderpack.LodProgramsTest.write;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The check the corpus packs go through (LodCorpus), on a pack whose LODs lie where they should and on wrong ones. */
final class LodPackDrawTest {
    @BeforeEach
    void drawLods() {
        HeadlessVulkan.assumeEnabled();
        PackEngineDefines.setDistantHorizons(true);
    }

    @AfterEach
    void drawNone() {
        PackEngineDefines.setDistantHorizons(false);
    }

    private static List<String> check(Path root, String vertex) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        write(shaders, "dh_terrain", vertex, FRAGMENT);
        List<String> failures = new ArrayList<>();
        LodPackDraw.check("pack", PackProbe.analyze(root), failures);
        return failures;
    }

    @Test
    void theGroundIsWhereItShouldBe(@TempDir Path root) throws IOException {
        assertEquals(List.of(), check(root, VERTEX));
    }

    @Test
    void anotherProjectionIsNoticed(@TempDir Path root) throws IOException {
        List<String> failures = check(root, VERTEX.replace("dhProjection", "gbufferProjection"));
        assertEquals(1, failures.size(), "its water takes the other branch");
        assertTrue(failures.get(0).startsWith("pack dh_terrain on the GPU: "), failures.toString());
    }

    /** Both programs bend the map the same way, or the LODs' shadows would fall somewhere else than terrain's. */
    @Test
    void shadowsFallWhereTerrainsDo(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        String shadow = """
                #version 330 compatibility
                void main() {
                    gl_Position = gl_ProjectionMatrix * gl_ModelViewMatrix * gl_Vertex;
                    gl_Position.xy /= abs(gl_Position.xy) * 0.8 + 0.2;
                    gl_Position.z *= 0.5;
                }
                """;
        String fragment = "#version 330 compatibility\nvoid main() { gl_FragData[0] = vec4(1.0); }\n";
        write(shaders, "shadow", shadow, fragment);
        write(shaders, "dh_shadow", shadow, fragment);
        assertEquals(List.of(), check(root, VERTEX));
        write(shaders, "dh_shadow", shadow.replace("0.8 + 0.2", "0.7 + 0.3"), fragment);
        List<String> failures = check(root, VERTEX);
        assertEquals(1, failures.size(), failures.toString());
        assertTrue(failures.get(0).startsWith("pack dh_shadow on the GPU: "), failures.toString());
    }

    /** What it draws where {@code move} has moved the solid LODs, seen from the camera. */
    private static List<String> moved(Path root, String move) throws IOException {
        String plain = "gl_Position = dhProjection * (gl_ModelViewMatrix * gl_Vertex);";
        assertTrue(VERTEX.contains(plain));
        return check(root, VERTEX.replace("uniform mat4 dhProjection;",
                "uniform mat4 dhProjection, gbufferModelView, gbufferModelViewInverse;").replace(plain,
                "vec4 at = gbufferModelViewInverse * (gl_ModelViewMatrix * gl_Vertex);\n" + move
                        + "\ngl_Position = dhProjection * (gbufferModelView * at);"));
    }

    /** World curvature, which packs offer, shows tops from below and bottoms from above, but no other sides. */
    @Test
    void aBentWorldLacksNothing(@TempDir Path root) throws IOException {
        for (String way : List.of("-", "+")) {
            List<String> failures = moved(root, "at.y " + way + "= dot(at.xz, at.xz) / 512.0;");
            assertEquals(1, failures.size(), failures.toString());
            assertFalse(failures.get(0).contains("left out"), failures.toString());
        }
    }

    @Test
    void aSideLeftOutIsNoticed(@TempDir Path root) throws IOException {
        List<String> failures = moved(root, "at.x = -at.x;");
        assertTrue(failures.stream().anyMatch(failure -> failure.contains("sides left out")), failures.toString());
    }
}
