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

import static net.chimera.shaderpack.LodProgramsTest.FRAGMENT;
import static net.chimera.shaderpack.LodProgramsTest.VERTEX;
import static net.chimera.shaderpack.LodProgramsTest.pack;
import static net.chimera.shaderpack.LodProgramsTest.write;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which of Distant Horizons' LODs a pack draws, and what a program of its own that fails costs it. */
final class LodPlanTest {
    @BeforeEach
    void drawLods() {
        PackEngineDefines.setDistantHorizons(true);
    }

    @AfterEach
    void drawNone() {
        PackEngineDefines.setDistantHorizons(false);
    }

    private static LodPlan lods(Path root) {
        return PackProbe.analyze(root).plan().lods();
    }

    @Test
    void aPackDrawsWhatItHasProgramsFor(@TempDir Path root) throws IOException {
        Path shaders = pack(root, "dh_terrain");
        assertEquals(new LodPlan(true, true, true, false, List.of()), lods(root));
        write(shaders, "dh_shadow", VERTEX, FRAGMENT);
        assertEquals(new LodPlan(true, true, true, true, List.of()), lods(root));
        Files.writeString(shaders.resolve("shaders.properties"), "dhShadow.enabled = false\n");
        assertFalse(lods(root).shadows(), "the pack switched them off");
        drawNone();
        assertEquals(new LodPlan(false, false, false, false, List.of()), lods(root));
    }

    /** Iris calls such a pack incompatible with Distant Horizons and draws no LODs over it. */
    @Test
    void aPackWithoutThemShowsNone(@TempDir Path root) throws IOException {
        pack(root, "dh_shadow");
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        assertFalse(analysis.plan().lods().shipped());
        assertFalse(analysis.plan().lods().drawn());
        assertTrue(analysis.report().deviations().contains(LodPlan.MISSING));
        drawNone();
        assertFalse(PackProbe.analyze(root).report().deviations().contains(LodPlan.MISSING));
    }

    @Test
    void aProgramThatFailsCostsTheLodsAlone(@TempDir Path root) throws IOException {
        Path shaders = pack(root, "dh_terrain");
        write(shaders, "dh_water", VERTEX, FRAGMENT.replace("uniform float dhFarPlane;",
                "uniform sampler3D volume;").replace("* dhFarPlane", "* texture(volume, vec3(0.0)).r"));
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        assertTrue(analysis.plan().shouldAttempt("gbuffers_terrain"));
        assertEquals(new LodPlan(true, false, false, false, List.of("dh_water")), analysis.plan().lods());
        assertFalse(SkippedPrograms.expected(analysis.report().program("dh_water")), "the player is told");
    }

    /** The pipelines are laid out around the records the draws bind, without a device to create them on. */
    @Test
    void itsProgramsBuildAroundTheRecords(@TempDir Path root) throws IOException {
        pack(root, "dh_terrain", "dh_water", "dh_generic", "dh_shadow");
        PackPlan plan = PackProbe.analyze(root).plan();
        for (LodProgram program : LodProgram.values()) {
            assertNotNull(LodPipelines.compile(plan.program(program.programName()), plan.advancedResources(), null),
                    program.programName());
        }
    }
}
