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
    /** Iris takes exactly two parts with one space between. Blocky's note after the size makes more of them. */
    @Test
    void aSizeIrisCannotSplitIsIgnored(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), """
                size.buffer.colortex1 = 0.5 0.5
                size.buffer.colortex2 = 0.5 0.5   # Half res
                size.buffer.colortex3 = 0.5  0.5
                size.buffer.colortex4 = 0.5,0.5
                size.buffer.colortex5 = 960x540
                """);
        Files.writeString(shaders.resolve("composite.fsh"), """
                #version 120
                /* DRAWBUFFERS:12345 */
                void main() {
                    gl_FragData[0] = gl_FragData[1] = gl_FragData[2] = gl_FragData[3] = gl_FragData[4] = vec4(1.0);
                }
                """);
        PackProbe.Analysis pack = PackProbe.analyze(root);
        PackTargetGraphPlan graph = PackTargetGraphPlan.build(pack.plan().programs(), pack.config(),
                1920, 1080, 8, 16384);
        assertEquals(960, graph.target(1).width());
        for (int target = 2; target <= 5; target++) assertEquals(1920, graph.target(target).width(), "" + target);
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
