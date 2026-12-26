// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** size.buffer target sizes, as Iris's TextureScaleOverride makes them. */
final class PackTargetSizeTest {
    /** Blocky notes "# Half res" after the size: Iris finds more than two parts and leaves the target full size. */
    @Test
    void aSizeWithANoteAfterItIsIgnored(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"),
                "size.buffer.colortex1 = 0.5 0.5\nsize.buffer.colortex2 = 0.5 0.5   # Half res\n");
        Files.writeString(shaders.resolve("composite.fsh"), """
                #version 120
                /* DRAWBUFFERS:12 */
                void main() { gl_FragData[0] = vec4(1.0); gl_FragData[1] = vec4(1.0); }
                """);
        PackProbe.Analysis pack = PackProbe.analyze(root);
        PackTargetGraphPlan graph = PackTargetGraphPlan.build(pack.plan().programs(), pack.config(),
                1920, 1080, 8, 16384);
        assertEquals(960, graph.target(1).width());
        assertEquals(1920, graph.target(2).width());
    }

    /** Iris truncates window * factor in float: 0.25 of 854 is 213, where rounding would make 214. */
    @Test
    void aRelativeSizeTruncatesAsIrisDoes() {
        assertEquals(213, PackTargetGraphPlan.parseDimension("0.25", 854));
        assertEquals(633, PackTargetGraphPlan.parseDimension("0.33", 1920));
        assertEquals(683, PackTargetGraphPlan.parseDimension("0.5", 1366));
        assertEquals(1, PackTargetGraphPlan.parseDimension("0.1", 1), "never below one texel");
        assertEquals(128, PackTargetGraphPlan.parseDimension("128", 854), "an absolute size stays");
        assertThrows(NumberFormatException.class, () -> PackTargetGraphPlan.parseDimension("0.0", 854));
    }
}
