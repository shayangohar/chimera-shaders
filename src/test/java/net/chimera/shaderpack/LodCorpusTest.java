// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static net.chimera.shaderpack.LodProgramsTest.FRAGMENT;
import static net.chimera.shaderpack.LodProgramsTest.VERTEX;
import static net.chimera.shaderpack.LodProgramsTest.pack;
import static net.chimera.shaderpack.LodProgramsTest.write;
import static org.junit.jupiter.api.Assertions.assertEquals;

final class LodCorpusTest {
    private static final String POST = """
            #version 330 compatibility
            %s
            /* RENDERTARGETS: 0 */
            layout(location = 0) out vec4 color;
            void main() { color = %s; }
            """;
    private static final String REJECTED = POST.formatted("uniform sampler3D volume;", "texture(volume, vec3(0.0))");

    /** What a dimension rejects by itself is no news, and what Distant Horizons rejects there is. */
    @Test
    void onlyWhatDistantHorizonsRejectsFails(@TempDir Path root) throws IOException {
        Path overworld = pack(root, "dh_terrain");
        Files.writeString(overworld.resolve("composite.fsh"), POST.formatted("", "vec4(1.0)"));
        Path nether = Files.createDirectories(overworld.resolve("world-1"));
        write(nether, "dh_terrain", VERTEX, FRAGMENT);
        write(nether, "dh_water", VERTEX, FRAGMENT.replace("uniform float dhFarPlane;", "uniform sampler3D volume;")
                .replace("* dhFarPlane", "* texture(volume, vec3(0.0)).r"));
        Files.writeString(nether.resolve("composite.fsh"), REJECTED);
        Files.writeString(nether.resolve("composite1.fsh"), REJECTED.replace("#version 330 compatibility\n",
                "#version 330 compatibility\n#ifndef DISTANT_HORIZONS\n#define texture(a, b) vec4(0.0)\n#endif\n"));
        List<String> failures = new ArrayList<>();
        LodCorpus.check(root, PackProbe.analyze(root), failures);
        assertEquals(List.of("composite1", "dh_water"), failures.stream()
                .map(failure -> failure.replaceAll(".*rejects (\\w+) in minecraft:the_nether .*", "$1")).toList());
    }
}
