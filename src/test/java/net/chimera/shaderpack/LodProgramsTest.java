// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A pack sees Distant Horizons only while it draws, as Iris 1.8.14 defines its macro. */
final class LodProgramsTest {
    @BeforeEach
    void drawLods() {
        PackEngineDefines.setDistantHorizons(true);
    }

    @AfterEach
    void drawNone() {
        PackEngineDefines.setDistantHorizons(false);
    }

    /** Iris defines it empty, so an #if on its value does not hold. */
    @Test
    void aLoadKeepsWhatItStartedWith(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        Files.writeString(shaders.resolve("final.fsh"), """
                #version 120
                #ifdef DISTANT_HORIZONS
                const int seen = 1;
                #endif
                #if DISTANT_HORIZONS
                const int one = 1;
                #endif
                void main() { gl_FragColor = vec4(1.0); }
                """);
        try (PackSource.LoadResult loaded = PackSource.loadResult(root)) {
            drawNone();
            assertFalse(PackEngineDefines.standard().containsKey("DISTANT_HORIZONS"));
            PackProbe.analyze(root, loaded);
            String prepared = loaded.programs().getFirst().preparedFragmentSource();
            assertTrue(prepared.contains("seen") && !prepared.contains("one"), prepared);
        }
        drawNone();
        try (PackSource.LoadResult without = PackSource.loadResult(root)) {
            drawLods();
            PackProbe.analyze(root, without);
            assertFalse(without.programs().getFirst().preparedFragmentSource().contains("seen"));
        }
    }
}
