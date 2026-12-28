// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.chimera.testing.TestPacks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CoreFamilyAdapterTest {
    @Test
    void coreFamilyAdapters() throws Exception {
        Path fixtureRoot = TestPacks.fixtures();
        Path supported = fixtureRoot.resolve("core_families/families");
        Path unsupported = fixtureRoot.resolve("core_families/unsupported_families");
        Path baseline = TestPacks.baseline("core_families");

        verifySupported(supported, baseline);
        verifyUnsupported(unsupported, baseline);
    }

    /** A pack's own gbuffers_block_translucent plans from its own file, into its own targets. */
    @Test
    void blockTranslucentOwnTargets(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        Path families = TestPacks.fixture("core_families/families/shaders");
        Files.copy(families.resolve("gbuffers_block.vsh"), shaders.resolve("gbuffers_block.vsh"));
        Files.copy(families.resolve("gbuffers_block.fsh"), shaders.resolve("gbuffers_block.fsh"));
        Files.copy(families.resolve("gbuffers_block.vsh"), shaders.resolve("gbuffers_block_translucent.vsh"));
        Files.writeString(shaders.resolve("gbuffers_block_translucent.fsh"), """
                #version 120
                uniform sampler2D texture;
                varying vec4 familyColor;
                varying vec2 familyUv;
                /* RENDERTARGETS:3 */
                void main() { gl_FragData[0] = texture2D(texture, familyUv) * familyColor; }
                """);
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        PackProgramPlan block = analysis.plan().program("gbuffers_block");
        PackProgramPlan text = analysis.plan().program("gbuffers_block_translucent");
        assertTrue(text != null && text.executable(), "own block-translucent program is not executable: "
                + (text == null ? "missing" : text.deviations()));
        assertEquals(List.of(3), text.geometryOutputPlan().targetPlan().targetSlots(), "block-entity text targets");
        assertEquals(List.of(0), block.geometryOutputPlan().targetPlan().targetSlots(), "block model targets");
    }

    private static void verifySupported(Path fixture, Path baseline) throws IOException {
        PackProbe.Analysis first = PackProbe.analyze(fixture);
        PackProbe.Analysis second = PackProbe.analyze(fixture);
        assertEquals(first.report().toJson(), second.report().toJson(),
                "supported report stability");
        for (String name : List.of("gbuffers_entities", "gbuffers_block", "gbuffers_hand")) {
            assertEntityLikePlan(first, name);
        }
        PackProgramPlan entityPlan = first.plan().program("gbuffers_entities");
        PackProgramPlan blockPlan = first.plan().program("gbuffers_block");
        for (PackProgramPlan plan : List.of(entityPlan, blockPlan)) {
            // block entities draw entity meshes placed by the pose, as entities do
            assertTrue(plan.convertedVertex() != null && plan.convertedVertex().contains("return vec4(Position, 1.0);"),
                    plan.name() + " bridge must read the host position as is");
        }
        PackProgramPlan blockText = first.plan().program("gbuffers_block_translucent");
        assertTrue(blockText != null && blockText.executable() && "gbuffers_block".equals(
                        first.resolution().resolution("gbuffers_block_translucent").selectedProgram()),
                "without its own file, block-entity text plans from gbuffers_block (Iris BlockTrans -> Block)");

        PackProgramPlan particles = first.plan().program("gbuffers_particles");
        assertTrue(particles != null && particles.executable(),
                "particle plan was not executable: "
                        + (particles == null ? List.of() : particles.deviations()));
        assertEquals(UniformRegistry.Stage.PARTICLE,
                particles.interfacePlan().effective(UniformRegistry.Stage.PARTICLE).stage(),
                "particle interface stage");
        assertTrue(particles.convertedVertex().contains("layout(location = 0) in vec3 Position"),
                "particle position input");
        assertTrue(particles.convertedFragment().contains("layout(location = 0) in vec4 particleColor"),
                "particle varying location");
        assertTrue(first.report().shouldAttempt("gbuffers_particles"),
                "particle report rejected");

        PackProgramPlan finalPlan = first.plan().program("final");
        assertTrue(finalPlan != null && finalPlan.executable(),
                "supported final pass was not executable");
        assertTrue(finalPlan.convertedFragment() != null
                        && finalPlan.convertedFragment().contains("texcoord"),
                "supported final pass was not converted with the fixed varying");

        ConformanceReport.ProgramReport sky = first.report().program("gbuffers_skybasic");
        assertTrue(sky != null, "sky family was not inventoried");
        assertTrue(first.report().shouldAttempt("gbuffers_skybasic"), "a lone sky fragment was rejected");
        verifyBaseline(first.report(), baseline, "families");
        if (TestPacks.printBaselines()) {
            printBaseline("families", first.report());
        }
        assertNoAbsolutePaths(first.report(), fixture);
    }

    /** An entity-like program converts onto the extended entity layout and stays eligible. */
    private static void assertEntityLikePlan(PackProbe.Analysis analysis, String name) {
        PackProgramPlan plan = analysis.plan().program(name);
        assertTrue(plan != null && plan.executable(),
                "entity-like plan was not executable: " + name
                        + " deviations=" + (plan == null ? "missing" : plan.deviations())
                        + " vertex=" + (plan == null ? "missing" : plan.convertedVertex() != null)
                        + " fragment=" + (plan == null ? "missing" : plan.convertedFragment() != null)
                        + " interface=" + (plan == null ? "missing" : plan.interfacePlan().deviations())
                        + " resolution=" + (plan == null || analysis.resolution() == null
                        ? "missing" : analysis.resolution().resolution(name))
                        + " stage=" + (plan == null ? "missing" : plan.interfacePlan().effective(
                        FamilyAdapterRegistry.stageFor(name)).stage()));
        FamilyAdapterPlan.VertexContract expectedContract = FamilyAdapterPlan.VertexContract.EXTENDED_ENTITY;
        assertEquals(expectedContract, plan.familyAdapter().vertexContract(),
                "entity-like contract: " + name);
        assertTrue(plan.convertedVertex() != null && plan.convertedVertex().contains("#version 460"),
                "entity-like vertex was not converted: " + name);
        assertTrue(plan.convertedFragment() != null && plan.convertedFragment().contains("#version 460"),
                "entity-like fragment was not converted: " + name);
        if (name.equals("gbuffers_hand")) {
            assertTrue(plan.convertedVertex().contains("layout(location = 2) in vec2 UV0"),
                    "hand primary vertex must use the actual arm entity UV layout");
            assertTrue(plan.convertedVertex().contains("layout(location = 4) in ivec2 UV2"),
                    "hand primary vertex omitted the arm lightmap input");
        }
        assertTrue(analysis.report().shouldAttempt(name),
                "entity-like report rejected: " + name);
    }

    /**
     * A world program with no lane names why: VulkanMod draws solid terrain in cutout_mipped, and Iris
     * draws gbuffers_textured_lit under no key of its own (ShaderKey). gbuffers_textured keeps its lanes
     * (MixinGameRenderer, TEXTURED and TEXTURED_COLOR).
     */
    @Test
    void unlanedProgramsNameTheirReason(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        String fragment = "#version 120\nvoid main() {\n/* DRAWBUFFERS:0 */\n gl_FragData[0] = vec4(1.0);\n}\n";
        for (String name : List.of("gbuffers_textured", "gbuffers_textured_lit", "gbuffers_terrain_solid",
                "begin1", "setup", "gbuffers_translucent", "shadow")) {
            Files.writeString(shaders.resolve(name + ".vsh"),
                    "#version 120\nvoid main() { gl_Position = ftransform(); }\n");
            Files.writeString(shaders.resolve(name + ".fsh"), fragment);
        }
        ConformanceReport report = PackProbe.analyze(root).report();
        // Iris's begin renderer runs begin1; it runs no setup program and reads no gbuffers_translucent
        assertTrue(report.program("begin1").deviations().contains("PASS_PROGRAM_UNSUPPORTED:begin1")
                && report.program("setup").deviations().contains("IRIS_PROGRAM_UNUSED:setup")
                && report.program("gbuffers_translucent").deviations()
                .contains("IRIS_PROGRAM_UNUSED:gbuffers_translucent"), "pass and unread reasons");
        PackPlan plan = PackProbe.analyze(root).plan();
        for (String lane : List.of("gbuffers_textured", "textured_color", "shadow_tex", "shadow_tex_color")) {
            assertTrue(report.shouldAttempt(lane) && plan.program(lane) != null && plan.program(lane).executable(),
                    lane + ": " + report.program(lane).deviations());
        }
        String textured = plan.program("gbuffers_textured").convertedFragment();
        assertTrue(textured.contains(UniformRegistry.ENTITY_ALPHA_REFERENCE), "TEXTURED tests the lane's reference");
        assertTrue(report.program("gbuffers_terrain_solid").deviations()
                .contains("TERRAIN_LAYER_MERGED_BY_HOST:gbuffers_terrain_solid"), "terrain_solid reason");
        assertTrue(report.program("gbuffers_textured_lit").deviations().contains("IRIS_FALLBACK_SOURCE_ONLY"),
                "textured_lit reason");
    }

    /**
     * A pack's shadow_water and shadow_cutout run on the shadow terrain lane, as Iris's SodiumPrograms
     * draw them; shadow_solid has no layer of its own, since VulkanMod's cutout_mipped holds solid blocks.
     */
    @Test
    void shadowLayerProgramsRunOnTheShadowLane(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        String vertex = "#version 120\nvarying vec2 uv;\n"
                + "void main() {\n gl_Position = ftransform();\n uv = gl_MultiTexCoord0.xy;\n}\n";
        String fragment = "#version 120\nuniform sampler2D tex;\nvarying vec2 uv;\n"
                + "void main() {\n gl_FragData[0] = texture2D(tex, uv);\n}\n";
        for (String name : List.of("shadow", "shadow_water", "shadow_cutout", "shadow_solid")) {
            Files.writeString(shaders.resolve(name + ".vsh"), vertex);
            Files.writeString(shaders.resolve(name + ".fsh"), fragment);
        }
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        for (String name : List.of("shadow_water", "shadow_cutout")) {
            PackProgramPlan layer = analysis.plan().program(name);
            assertTrue(layer.executable() && layer.convertedVertex() != null
                    && !analysis.plan().isProgramAlias(name), name + ": " + layer.deviations());
        }
        assertTrue(analysis.report().program("shadow_solid").deviations()
                .contains("TERRAIN_LAYER_MERGED_BY_HOST:shadow_solid"), "shadow_solid reason");
        // the registry puts a program on the shadow terrain lane; a shadow_ prefix alone does not
        assertTrue(FamilyAdapterRegistry.isShadowTerrain("shadow")
                        && FamilyAdapterRegistry.isShadowTerrain("shadow_water")
                        && FamilyAdapterRegistry.isShadowTerrain("shadow_cutout")
                        && !FamilyAdapterRegistry.isShadowTerrain("shadow_solid")
                        && !FamilyAdapterRegistry.isShadowTerrain("shadow_entities")
                        && FamilyAdapterRegistry.laneProgram("shadow_cutout").equals("shadow")
                        && FamilyAdapterRegistry.laneProgram("shadow_entities").equals("shadow_entities"),
                "shadow terrain lane");
    }

    /**
     * Zephyr Starlight ships a program for each shadow terrain layer and no plain shadow. Iris draws them all, and
     * the geometry stage of its solid one means voxels to Iris's culling.
     */
    @Test
    void perLayerProgramsAloneMakeAShadowPass(@TempDir Path root) throws IOException {
        List<String> layers = List.of("shadow_solid", "shadow_cutout", "shadow_water");
        PackPlan plan = shadowPack(root.resolve("all"), "", layers);
        for (String name : List.of("shadow", "shadow_cutout", "shadow_water")) {
            assertTrue(plan.shouldAttempt(name) && plan.program(name) != null && plan.program(name).executable(),
                    name + " draws no layer");
        }
        assertTrue(plan.program("shadow").program().fragmentPath().endsWith("shadow_solid.fsh"),
                "shadow is the solid layer's program");
        assertEquals(ShadowCullingPlan.State.DISTANCE, plan.shadowCulling().state());
        assertTrue(plan.program("shadow_entities") == null, "entities fall back to a plain shadow alone");

        plan = shadowPack(root.resolve("cutout"), "", List.of("shadow_cutout"));
        assertTrue(plan.program("shadow") != null && plan.program("shadow").executable(), "with one layer's program");

        plan = shadowPack(root.resolve("off"), "program.shadow.enabled=false\n", List.of("shadow", "shadow_solid"));
        assertTrue(!plan.isProgramDisabled("shadow") && plan.shouldAttempt("shadow")
                && plan.program("shadow").program().fragmentPath().endsWith("shadow_solid.fsh"),
                "switching shadow off leaves the solid layer its own program");
        plan = shadowPack(root.resolve("none"), "program.shadow.enabled=false\n", List.of("shadow"));
        assertTrue(plan.isProgramDisabled("shadow") && !plan.shouldAttempt("shadow"), "nothing left to draw");
    }

    /** A pack that reads its shadow map, whose shadow programs {@code names} each have a geometry stage. */
    private static PackPlan shadowPack(Path root, String properties, List<String> names) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), "shadow.enabled=true\n" + properties);
        for (String name : names) {
            Files.writeString(shaders.resolve(name + ".vsh"), """
                    #version 430 compatibility
                    out vec2 corner;
                    void main() { gl_Position = ftransform(); corner = gl_MultiTexCoord0.xy; }
                    """);
            Files.writeString(shaders.resolve(name + ".gsh"), """
                    #version 430 compatibility
                    layout(triangles) in;
                    layout(triangle_strip, max_vertices = 3) out;
                    in vec2 corner[3];
                    out vec2 uv;
                    void main() {
                        for (int i = 0; i < 3; i++) {
                            gl_Position = gl_in[i].gl_Position;
                            uv = corner[i];
                            EmitVertex();
                        }
                        EndPrimitive();
                    }
                    """);
            Files.writeString(shaders.resolve(name + ".fsh"), """
                    #version 430 compatibility
                    uniform sampler2D gtexture;
                    in vec2 uv;
                    layout(location = 0) out vec4 colour;
                    void main() { colour = texture(gtexture, uv); }
                    """);
        }
        return PackProbe.analyze(root).plan();
    }

    private static void verifyUnsupported(Path fixture, Path baseline) throws IOException {
        PackProbe.Analysis analysis = PackProbe.analyze(fixture);
        assertTrue(analysis.report().shouldAttempt("final"),
                "unrelated final pass was rejected");
        PackProgramPlan finalPlan = analysis.plan().program("final");
        assertTrue(finalPlan != null && finalPlan.executable(),
                "unsupported fixture identity final was not executable");
        // Iris draws entities_glowing under no key of its own
        ConformanceReport.ProgramReport glowing = analysis.report().program("gbuffers_entities_glowing");
        assertTrue(glowing != null, "unsupported family was not inventoried");
        assertEquals(ConformanceReport.SupportStatus.UNSUPPORTED, glowing.support(), "glowing status");
        assertTrue(!analysis.report().shouldAttempt("gbuffers_entities_glowing"),
                "unsupported family remained eligible");
        assertTrue(glowing.deviations().contains("IRIS_FALLBACK_SOURCE_ONLY"), "glowing reason");
        verifyBaseline(analysis.report(), baseline, "unsupported_families");
        if (TestPacks.printBaselines()) {
            printBaseline("unsupported_families", analysis.report());
        }
        assertNoAbsolutePaths(analysis.report(), fixture);
    }

    private static void verifyBaseline(
            ConformanceReport report, Path baselinePath, String fixtureName) throws IOException {
        JsonObject root = JsonParser.parseString(
                Files.readString(baselinePath, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject entry = root.getAsJsonObject("fixtures").getAsJsonObject(fixtureName);
        assertTrue(entry != null, "baseline entry is missing: " + fixtureName);
        String expectedHash = entry.has("reportSha256")
                ? entry.get("reportSha256").getAsString() : "TO_BE_FILLED";
        if (!"TO_BE_FILLED".equals(expectedHash)) {
            assertEquals(expectedHash, report.sha256(), "report hash: " + fixtureName);
        }
        if (entry.has("sourceHashes")) {
            Map<String, String> expected = new TreeMap<>();
            for (Map.Entry<String, JsonElement> value
                    : entry.getAsJsonObject("sourceHashes").entrySet()) {
                expected.put(value.getKey(), value.getValue().getAsString());
            }
            assertEquals(expected, sourceHashes(report), "source hashes: " + fixtureName);
        }
        if (entry.has("expectedExecutablePrograms")) {
            assertEquals(strings(entry.getAsJsonArray("expectedExecutablePrograms")),
                    report.programs().stream()
                            .filter(value -> value.support() == ConformanceReport.SupportStatus.SUPPORTED
                                    || value.support() == ConformanceReport.SupportStatus.SUPPORTED_WITH_DEVIATION)
                            .map(ConformanceReport.ProgramReport::name).sorted().toList(),
                    "executable baseline: " + fixtureName);
        }
        if (entry.has("expectedFallbackPrograms")) {
            assertEquals(strings(entry.getAsJsonArray("expectedFallbackPrograms")),
                    report.programs().stream()
                            .filter(value -> value.support() == ConformanceReport.SupportStatus.IDENTITY_FALLBACK)
                            .map(ConformanceReport.ProgramReport::name).sorted().toList(),
                    "fallback baseline: " + fixtureName);
        }
        if (entry.has("expectedUnsupportedPrograms")) {
            assertEquals(strings(entry.getAsJsonArray("expectedUnsupportedPrograms")),
                    report.programs().stream()
                            .filter(value -> value.support() == ConformanceReport.SupportStatus.UNSUPPORTED)
                            .map(ConformanceReport.ProgramReport::name).sorted().toList(),
                    "unsupported baseline: " + fixtureName);
        }
        if (entry.has("expectedDeviations")) {
            assertEquals(strings(entry.getAsJsonArray("expectedDeviations")),
                    allDeviations(report), "deviations: " + fixtureName);
        }
    }

    private static Map<String, String> sourceHashes(ConformanceReport report) {
        Map<String, String> result = new TreeMap<>();
        for (ConformanceReport.ProgramReport program : report.programs()) {
            program.sourceHashes().forEach(result::putIfAbsent);
        }
        return result;
    }

    private static void printBaseline(String name, ConformanceReport report) {
        System.out.println("[chimera] core families baseline " + name + " reportSha256=" + report.sha256());
        sourceHashes(report).forEach((path, hash) ->
                System.out.println("[chimera] core families baseline " + name + " source " + path + "=" + hash));
        System.out.println("[chimera] core families baseline " + name + " deviations=" + allDeviations(report));
    }

    private static List<String> allDeviations(ConformanceReport report) {
        List<String> result = new ArrayList<>(report.deviations());
        for (ConformanceReport.ProgramReport program : report.programs()) {
            result.addAll(program.deviations());
        }
        return result.stream().distinct().sorted().toList();
    }

    private static List<String> strings(Iterable<JsonElement> values) {
        List<String> result = new ArrayList<>();
        values.forEach(value -> result.add(value.getAsString()));
        return result;
    }

    private static void assertNoAbsolutePaths(ConformanceReport report, Path fixture) {
        String json = report.toJson();
        assertTrue(!json.contains(fixture.toAbsolutePath().toString()),
                "report contains an absolute fixture path");
        assertTrue(!json.matches("(?s).*\\b(?:timestamp|generatedAt)\\b.*"),
                "report contains a timestamp field");
    }
}
