// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.render.PackFailureNotices;
import net.chimera.render.shader.HostPipelineLayout;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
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
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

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
        assertEquals(new LodPlan(true, true, true, true, false, false, List.of()), lods(root));
        write(shaders, "dh_shadow", VERTEX, FRAGMENT);
        assertEquals(new LodPlan(true, true, true, true, true, false, List.of()), lods(root));
        Files.writeString(shaders.resolve("shaders.properties"), "dhShadow.enabled = true\n");
        assertEquals(new LodPlan(true, true, true, true, true, true, List.of()), lods(root));
        Files.writeString(shaders.resolve("shaders.properties"), "dhShadow.enabled = false\n");
        assertFalse(lods(root).shadows(), "the pack switched them off");
        drawNone();
        assertEquals(new LodPlan(false, false, false, false, false, false, List.of()), lods(root));
    }

    /** Iris leaves out Distant Horizons' clouds alone, and lets its own switch decide before the game's. */
    @Test
    void cloudsGoWithThePacksSwitches(@TempDir Path root) throws IOException {
        Path properties = pack(root, "dh_terrain").resolve("shaders.properties");
        for (String[] each : new String[][] {{"clouds = off", "false"}, {"dhClouds = off", "false"},
                {"dhClouds = on\nclouds = off", "true"}, {"dhClouds = off\nclouds = fancy", "false"},
                {"clouds = fast", "true"}, {"dhClouds = maybe\nclouds = off", "false"}}) {
            Files.writeString(properties, each[0] + "\n");
            assertEquals(Boolean.valueOf(each[1]), lods(root).clouds(), each[0]);
            assertTrue(lods(root).generic(), "beacons still draw");
        }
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
        assertEquals(new LodPlan(true, false, false, false, false, false, List.of("dh_water")), analysis.plan().lods());
        assertFalse(SkippedPrograms.expected(analysis.report().program("dh_water")), "the player is told");
    }

    /** Without a reader once water is drawn, both of the LODs' depths stay one image. */
    @Test
    void aCopyOfTheDepthIsKeptOnlyForItsReaders(@TempDir Path root) throws IOException {
        Path shaders = pack(root, "dh_terrain");
        // dh_water draws with dh_terrain's program, which reads it
        assertTrue(LodPlan.readsOpaqueDepth(PackProbe.analyze(root).plan()));
        String blind = FRAGMENT.replace("texelFetch(dhDepthTex1, ivec2(gl_FragCoord.xy), 0).r", "1.0");
        write(shaders, "dh_water", VERTEX, blind);
        assertFalse(LodPlan.readsOpaqueDepth(PackProbe.analyze(root).plan()), "terrain comes before the water");
        write(shaders, "dh_terrain", VERTEX, blind);
        String post = """
                #version 330 compatibility
                uniform sampler2D %s;
                /* RENDERTARGETS: 0 */
                layout(location = 0) out vec4 color;
                void main() { color = texelFetch(%s, ivec2(gl_FragCoord.xy), 0); }
                """;
        Files.writeString(shaders.resolve("deferred.fsh"), post.replace("%s", "dhDepthTex1"));
        Files.writeString(shaders.resolve("composite.fsh"), post.replace("%s", "dhDepthTex0"));
        assertFalse(LodPlan.readsOpaqueDepth(PackProbe.analyze(root).plan()));
        Files.writeString(shaders.resolve("composite.fsh"), post.replace("%s", "dhDepthTex1"));
        assertTrue(LodPlan.readsOpaqueDepth(PackProbe.analyze(root).plan()));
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

    /** Distant Horizons blends water into the shadow map and nothing else, unless the pack sets a blend. */
    @Test
    void onlyWaterBlendsIntoTheShadowMap(@TempDir Path root) throws IOException {
        Path shaders = pack(root, "dh_terrain", "dh_shadow");
        PackBlendPlan unset = PackProbe.analyze(root).plan().program("dh_shadow").blendPlan();
        assertArrayEquals(new PackBlendPlan.Mode[2], unset.shadowAttachments(2, null), "as each draw has it");
        Files.writeString(shaders.resolve("shaders.properties"), "blend.dh_shadow = off\n");
        PackBlendPlan off = PackProbe.analyze(root).plan().program("dh_shadow").blendPlan();
        assertArrayEquals(new PackBlendPlan.Mode[]{PackBlendPlan.Mode.OFF, PackBlendPlan.Mode.OFF},
                off.shadowAttachments(2, null));
    }

    /** These compile after the load, so nothing else would tell the player. */
    @Test
    void aProgramThatDoesNotBuildIsTold() {
        LodPipelines.recordUnbuilt("dh_water",
                new PackPipelines.PreparationFailure("descriptor-contract", "EXPECTED_CONTRACT_FAILURE"));
        assertTrue(PackFailureNotices.current().stream().anyMatch(told -> told.subject().equals("dh_water")
                && told.outcome() == PackFailureNotices.Outcome.SKIPPED
                && told.reason().equals("EXPECTED_CONTRACT_FAILURE")));
    }

    /** The three come after all that is the program's own, storage buffers and images among it, whatever draws. */
    @Test
    void theRecordsAreTheLastOfItsBuffers() {
        PackDescriptorLayout program = new PackDescriptorLayout(
                List.of(new PackDescriptorLayout.UniformBlock(0, VK_SHADER_STAGE_VERTEX_BIT, 16, List.of())),
                List.of(new PackDescriptorLayout.StorageBuffer(2, VK_SHADER_STAGE_VERTEX_BIT, 16, 0)),
                List.of(new PackDescriptorLayout.ImageSlot(1, "sampler2D", "Sampler0", 0),
                        new PackDescriptorLayout.ImageSlot(3, "sampler2D", "Sampler2", 2)), null);
        PackDescriptorLayout around = LodPipelines.descriptors(program, 4);
        List<UBO> all = HostPipelineLayout.uniformBuffers(around, HostPipelineLayout.UniformSource.HOST_ONLY);
        assertEquals(List.of(0, 2, 4, 5, 6), all.stream().map(UBO::getBinding).toList());
        assertEquals(List.of(4, 5, 6), LodPipelines.buffers(all).stream().map(UBO::getBinding).toList());
        // no pack buffer has a negative index, so its owner leaves these to the draw
        assertEquals(List.of(0, -1, -2, -3), around.storageBuffers().stream()
                .map(PackDescriptorLayout.StorageBuffer::logicalIndex).toList());
        String stage = LodStages.PREAMBLE + "void main() {}\n";
        for (String drawn : List.of(LodStages.drawn(stage, 4), LodStages.drawnAsBoxes(stage, 4))) {
            assertTrue(drawn.contains("#define CHIMERA_DH_QUADS 4\n#define CHIMERA_DH_MODELS 5\n"
                    + "#define CHIMERA_DH_ORIGINS 6\n"), drawn);
        }
    }
}
