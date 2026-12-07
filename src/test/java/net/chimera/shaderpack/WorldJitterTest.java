// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With DLSS on, every world program's path to the rasterizer shifts its position by Chimera's jitter exactly
 * once, in its last stage, and nothing else changes; post and shadow programs never shift (WorldJitter).
 */
final class WorldJitterTest {
    private static final String VERTEX = """
            #version 120
            varying vec2 texcoord;
            void main() {
                gl_Position = ftransform();
                texcoord = gl_MultiTexCoord0.xy;
            }
            """;
    private static final String FRAGMENT = """
            #version 120
            uniform sampler2D texture;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(texture, texcoord);
            }
            """;

    @AfterEach
    void off() {
        WorldJitter.setEnabled(false);
    }

    @Test
    void theAuthoredMainRunsThenShifts() {
        String shifted = WorldJitter.afterEntry("#version 330\n#extension GL_ARB_shading_language_packing : enable\n"
                + "void main() { gl_Position = vec4(1.0); }\n");
        assertTrue(shifted.startsWith("#version 330\n#extension GL_ARB_shading_language_packing : enable\n"
                + "uniform vec2 " + UniformRegistry.CLIP_JITTER + ";\n"), shifted);
        assertTrue(shifted.contains("void " + WorldJitter.UNJITTERED_ENTRY + "() { gl_Position = vec4(1.0); }"),
                shifted);
        assertTrue(shifted.endsWith("void main() {\n    " + WorldJitter.UNJITTERED_ENTRY + "();\n    "
                + WorldJitter.SHIFT + "\n}\n"), shifted);
        assertEquals(1, WorldJitter.count(shifted));
        String noPosition = "#version 330\nvoid main() {}\n";
        assertSame(noPosition, WorldJitter.afterEntry(noPosition));
    }

    @Test
    void eachEmitShiftsAndKeepsTheUnshiftedPosition() {
        String geometry = """
                #version 330
                layout(triangles) in;
                layout(triangle_strip, max_vertices = 3) out;
                void emit(int i) { gl_Position = gl_in[i].gl_Position; EmitVertex(); }
                void main() { for (int i = 0; i < 3; i++) emit(i); EndPrimitive(); }
                """;
        String shifted = WorldJitter.atEmits(geometry);
        assertTrue(shifted.contains("uniform vec2 " + UniformRegistry.CLIP_JITTER + ";\nlayout(triangles) in;"),
                shifted);
        assertTrue(shifted.contains("void " + WorldJitter.JITTERED_EMIT + "();\nvoid emit(int i)"), shifted);
        assertTrue(shifted.contains("gl_in[i].gl_Position; " + WorldJitter.JITTERED_EMIT + "(); }"), shifted);
        assertTrue(shifted.endsWith("    vec4 chimeraUnjitteredPosition = gl_Position;\n    " + WorldJitter.SHIFT
                + "\n    EmitVertex();\n    gl_Position = chimeraUnjitteredPosition;\n}\n"), shifted);
        assertEquals(1, WorldJitter.count(shifted));
        String noEmit = "#version 330\nvoid main() {}\n";
        assertSame(noEmit, WorldJitter.atEmits(noEmit));
    }

    @Test
    void onlyWorldProgramsShift() {
        for (UniformRegistry.Stage stage : UniformRegistry.Stage.values()) {
            assertEquals(stage != UniformRegistry.Stage.POST && !stage.shadowPass(), WorldJitter.jitters(stage),
                    stage.name());
        }
    }

    @Test
    void worldFamiliesShiftOnceAndOnlyWithDlss() {
        for (String name : List.of("gbuffers_terrain", "gbuffers_water", "gbuffers_entities", "gbuffers_hand",
                "gbuffers_basic", "gbuffers_textured", "gbuffers_skybasic", "gbuffers_clouds", "gbuffers_weather",
                "gbuffers_particles", "gbuffers_block", "gbuffers_spidereyes")) {
            PackProgramPlan plain = plan(name, false);
            PackProgramPlan shifted = plan(name, true);
            assertTrue(plain.executable(), name + " plain: " + plain.deviations());
            assertTrue(shifted.executable(), name + " shifted: " + shifted.deviations());
            assertEquals(0, WorldJitter.count(plain.convertedVertex()), name);
            assertEquals(1, WorldJitter.count(shifted.convertedVertex()), name);
            assertTrue(shifted.convertedVertex().contains(UniformRegistry.CLIP_JITTER), name);
        }
    }

    /** The programs that take DLSS's mip bias are the ones it jitters; the output resolve is neither. */
    @Test
    void worldProgramsAreNamedAsTheyShift() {
        for (String name : List.of("gbuffers_terrain", "gbuffers_water", "gbuffers_entities", "gbuffers_hand",
                "gbuffers_skybasic", "gbuffers_weather", "gbuffers_particles")) {
            assertTrue(WorldJitter.worldProgram(name), name);
        }
        for (String name : List.of("prepare", "deferred1", "composite", "final", "shadow", "shadow_entities",
                "shadowcomp", "identity")) {
            assertFalse(WorldJitter.worldProgram(name), name);
        }
    }

    @Test
    void postAndShadowProgramsNeverShift() {
        for (String name : List.of("composite", "final", "deferred", "shadow")) {
            PackProgramPlan shifted = plan(name, true);
            assertTrue(shifted.convertedVertex() != null, name + ": " + shifted.deviations());
            assertEquals(0, WorldJitter.count(shifted.convertedVertex()), name);
        }
    }

    /** A load decides the jitter when it begins, so a dimension it analyses later shifts as the first did. */
    @Test
    void aLoadKeepsTheJitterItBeganWith(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        Files.writeString(shaders.resolve("gbuffers_textured.vsh"), VERTEX);
        Files.writeString(shaders.resolve("gbuffers_textured.fsh"), FRAGMENT);
        WorldJitter.setEnabled(true);
        try (PackSource.LoadResult loaded = PackSource.loadResult(root)) {
            WorldJitter.setEnabled(false);
            loaded.selectDimension("minecraft:the_nether");
            PackProgramPlan textured = PackProbe.analyze(root, loaded).plan().programs().stream()
                    .filter(plan -> plan.name().equals("gbuffers_textured")).findFirst().orElseThrow();
            assertEquals(1, WorldJitter.count(textured.convertedVertex()));
        }
    }

    /** A legacy terrain program with a geometry stage is refused with or without the jitter, on the legacy format. */
    @Test
    void legacyTerrainWithAGeometryStageStaysRefused(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), VERTEX.replace("texcoord", "vertexTexcoord"));
        Files.writeString(shaders.resolve("gbuffers_terrain.gsh"), """
                #version 150
                layout(triangles) in;
                layout(triangle_strip, max_vertices = 3) out;
                in vec2 vertexTexcoord[];
                out vec2 texcoord;
                void main() {
                    for (int i = 0; i < 3; i++) {
                        gl_Position = gl_in[i].gl_Position;
                        texcoord = vertexTexcoord[i];
                        EmitVertex();
                    }
                    EndPrimitive();
                }
                """);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), FRAGMENT);
        for (boolean jitter : new boolean[] {false, true}) {
            WorldJitter.setEnabled(jitter);
            PackPlan plan = PackProbe.analyze(root).plan();
            PackProgramPlan terrain = plan.programs().stream()
                    .filter(program -> program.name().equals("gbuffers_terrain")).findFirst().orElseThrow();
            assertFalse(terrain.executable(), "jitter " + jitter);
            assertFalse(terrain.terrainMaterial().modern(), "jitter " + jitter);
        }
    }

    private static PackProgramPlan plan(String name, boolean jitter) {
        WorldJitter.setEnabled(jitter);
        return PackPlanBuilder.build(new PackProgram(name, FRAGMENT, null, VERTEX, null), null);
    }

    /**
     * A corpus pack planned again with the jitter: the same programs run, each world program's path to the
     * rasterizer shifts once, in its last stage, and every other program converts as without it. Returns the
     * world paths checked.
     */
    static int checkPack(Path pack, PackProbe.Analysis plain, PackProbe.Analysis jittered, List<String> failures) {
        String key = pack.getFileName().toString();
        Set<String> runs = executable(plain);
        Set<String> runsJittered = executable(jittered);
        if (!runs.equals(runsJittered)) {
            failures.add(key + ": the jitter changes which programs run: " + runs + " -> " + runsJittered);
        }
        Map<String, List<String>> unshifted = new HashMap<>();
        plain.plan().programs().forEach(plan -> unshifted.putIfAbsent(plan.name(), converted(plan)));
        int paths = 0;
        for (PackProgramPlan plan : jittered.plan().programs()) {
            if (!plan.executable() || plan.convertedVertex() == null) continue;
            if (!WorldJitter.jitters(FamilyAdapterRegistry.stageFor(plan.name()))) {
                if (!converted(plan).equals(unshifted.get(plan.name()))) {
                    failures.add(key + " " + plan.name() + ": converts differently with the jitter");
                }
                continue;
            }
            List<String> chain = new ArrayList<>();
            for (String source : new String[] {plan.convertedVertex(), plan.convertedTessControl(),
                    plan.convertedTessEvaluation(), plan.convertedGeometry()}) {
                if (source != null) chain.add(source);
            }
            int total = chain.stream().mapToInt(WorldJitter::count).sum();
            paths++;
            if (total != 1) {
                failures.add(key + " " + plan.name() + ": shifts " + total + " times");
            } else if (WorldJitter.count(chain.get(chain.size() - 1)) != 1) {
                failures.add(key + " " + plan.name() + ": shifts before its last stage");
            }
        }
        return paths;
    }

    private static List<String> converted(PackProgramPlan plan) {
        return Arrays.asList(plan.convertedVertex(), plan.convertedTessControl(), plan.convertedTessEvaluation(),
                plan.convertedGeometry(), plan.convertedFragment());
    }

    private static Set<String> executable(PackProbe.Analysis analysis) {
        return analysis.plan().programs().stream().filter(PackProgramPlan::executable).map(PackProgramPlan::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * Plans a corpus pack as a DLSS session loads it: with DLSS's option overrides alone, held against its
     * {@code plain} analysis, then with the jitter too, held against that. Compiles the programs the overrides change
     * and the jittered world programs; returns the world paths checked.
     */
    static int checkCorpusPack(Path pack, PackProbe.Analysis plain, List<String> failures) throws Exception {
        DlssPackOverrides.setEnabled(true);
        try {
            PackProbe.Analysis overridden = PackProbe.analyze(pack);
            if (overridden.plan() == null) {
                failures.add(pack.getFileName() + ": no plan with DLSS's overrides");
                return 0;
            }
            checkOverrides(pack, plain, overridden, failures);
            WorldJitter.setEnabled(true);
            PackProbe.Analysis jittered = PackProbe.analyze(pack);
            if (jittered.plan() == null) {
                failures.add(pack.getFileName() + ": no plan with the jitter");
                return 0;
            }
            int paths = checkPack(pack, overridden, jittered, failures);
            PackCompileTest.compilePrograms(pack, jittered,
                            name -> WorldJitter.jitters(FamilyAdapterRegistry.stageFor(name)))
                    .forEach(failure -> failures.add(pack.getFileName() + " with the jitter " + failure));
            return paths;
        } finally {
            WorldJitter.setEnabled(false);
            DlssPackOverrides.setEnabled(false);
        }
    }

    /**
     * DLSS's overrides stop no program a switch doesn't turn off, so none falls back, and every program they change
     * compiles.
     */
    static void checkOverrides(Path pack, PackProbe.Analysis plain, PackProbe.Analysis overridden,
                               List<String> failures) {
        String key = pack.getFileName().toString();
        Set<String> stopped = executable(plain);
        stopped.removeAll(executable(overridden));
        for (String name : stopped) {
            ConformanceReport.ProgramReport report = overridden.report().program(name);
            List<String> deviations = report == null ? List.of() : report.deviations();
            if (deviations.stream().noneMatch(deviation -> deviation.startsWith("PROGRAM_DISABLED"))) {
                failures.add(key + " " + name + ": DLSS's overrides stop it " + deviations);
            }
        }
        Map<String, List<String>> before = new HashMap<>();
        plain.plan().programs().forEach(plan -> before.putIfAbsent(plan.name(), converted(plan)));
        Set<String> changed = overridden.plan().programs().stream().filter(PackProgramPlan::executable)
                .filter(plan -> !converted(plan).equals(before.get(plan.name()))).map(PackProgramPlan::name)
                .collect(Collectors.toSet());
        PackCompileTest.compilePrograms(pack, overridden, changed::contains)
                .forEach(failure -> failures.add(key + " with DLSS's overrides " + failure));
    }
}
