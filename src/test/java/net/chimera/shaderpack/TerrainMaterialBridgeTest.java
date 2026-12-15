// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.chimera.testing.TestPacks;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TerrainMaterialBridgeTest {
    @Test
    void terrainMaterialBridge() throws Exception {
        Path root = TestPacks.fixtures();
        Path supportedRoot = root.resolve("terrain_water/terrain_water");
        PackProbe.Analysis analysis = PackProbe.analyze(supportedRoot);
        PackPlan plan = analysis.plan();
        assertTrue(plan != null, "fixture plan is missing");
        assertTrue(plan.terrainMaterial().modern(), "modern terrain material plan was not selected");
        // Iris carries separateAo in the colour's alpha, so it does not widen the layout
        assertTrue(plan.terrainShading().separateAo(), "the fixture's separateAo was not read");
        // at_midBlock and at_tangent are declared but never read, so they go, as Iris drops dead attributes
        assertEquals(EnumSet.of(TerrainVertexInputs.ENTITY, TerrainVertexInputs.MID_TEX_COORD),
                plan.terrainMaterial().inputs(), "the inputs the fixture reads");
        assertEquals(24, plan.terrainMaterial().stride(), "two inputs under separateAo");
        assertEquals(24, ChimeraVertexFormats.terrainFormat(plan.terrainMaterial()).getVertexSize(),
                "two inputs' format under separateAo");

        verifyModernProgram(plan, "gbuffers_terrain");
        verifyModernProgram(plan, "gbuffers_water");
        assertTrue(plan.shouldAttempt("gbuffers_terrain"), "modern terrain was rejected by shouldAttempt");
        assertTrue(plan.shouldAttempt("gbuffers_water"), "modern water was rejected by shouldAttempt");

        Path unsupportedRoot = root.resolve("terrain_water/unsupported_terrain");
        PackProbe.Analysis unsupported = PackProbe.analyze(unsupportedRoot);
        PackProgramPlan unsupportedPlan = require(unsupported.plan(), "gbuffers_terrain");
        assertTrue(!unsupportedPlan.executable(), "unsupported modern terrain was installed");
        assertTrue(unsupportedPlan.deviations().stream().anyMatch(value ->
                        value.contains("UNSUPPORTED") || value.startsWith("TRANSLATION_UNSUPPORTED:")),
                "unsupported modern terrain has no named fallback");
        assertTrue(!unsupported.plan().shouldAttempt("gbuffers_terrain"),
                "unsupported modern terrain still passes shouldAttempt");

        if (TestPacks.printBaselines()) {
            printBaseline("terrain_water", analysis);
            printBaseline("unsupported_terrain", unsupported);
            return;
        }
        verifyBaseline(analysis, root.resolve("baselines/terrain_water.json"), "terrain_water");
        verifyBaseline(unsupported, root.resolve("baselines/terrain_water.json"), "unsupported_terrain");
    }

    private static void verifyBaseline(
            PackProbe.Analysis analysis, Path baselinePath, String fixtureName) throws IOException {
        assertTrue(Files.isRegularFile(baselinePath), "baseline is missing");
        JsonObject root = JsonParser.parseString(
                Files.readString(baselinePath, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject fixtures = root.getAsJsonObject("fixtures");
        assertTrue(fixtures != null && fixtures.has(fixtureName),
                "baseline entry is missing: " + fixtureName);
        JsonObject entry = fixtures.getAsJsonObject(fixtureName);
        String reportHash = entry.get("reportSha256").getAsString();
        assertEquals(reportHash, analysis.report().sha256(),
                "report hash: " + fixtureName);
        Map<String, String> expectedSources = new TreeMap<>();
        for (Map.Entry<String, JsonElement> value
                : entry.getAsJsonObject("sourceHashes").entrySet()) {
            expectedSources.put(value.getKey(), value.getValue().getAsString());
        }
        assertEquals(expectedSources, sourceHashes(analysis.report()),
                "source hashes: " + fixtureName);
        assertEquals(strings(entry.getAsJsonArray("expectedExecutablePrograms")),
                programsWithStatus(analysis.report(), ConformanceReport.SupportStatus.SUPPORTED,
                        ConformanceReport.SupportStatus.SUPPORTED_WITH_DEVIATION),
                "executable programs: " + fixtureName);
        assertEquals(strings(entry.getAsJsonArray("expectedFallbackPrograms")),
                programsWithStatus(analysis.report(), ConformanceReport.SupportStatus.IDENTITY_FALLBACK),
                "fallback programs: " + fixtureName);
        assertEquals(strings(entry.getAsJsonArray("expectedUnsupportedPrograms")),
                programsWithStatus(analysis.report(), ConformanceReport.SupportStatus.UNSUPPORTED),
                "unsupported programs: " + fixtureName);
        assertEquals(strings(entry.getAsJsonArray("expectedDeviations")),
                allDeviations(analysis.report()),
                "deviations: " + fixtureName);
    }

    private static Map<String, String> sourceHashes(ConformanceReport report) {
        Map<String, String> result = new TreeMap<>();
        for (ConformanceReport.ProgramReport program : report.programs()) {
            program.sourceHashes().forEach(result::putIfAbsent);
        }
        return result;
    }

    private static List<String> programsWithStatus(
            ConformanceReport report, ConformanceReport.SupportStatus... statuses) {
        Set<ConformanceReport.SupportStatus> expected = Set.of(statuses);
        return report.programs().stream()
                .filter(value -> expected.contains(value.support()))
                .map(ConformanceReport.ProgramReport::name)
                .sorted().toList();
    }

    private static List<String> allDeviations(ConformanceReport report) {
        return report.programs().stream()
                .flatMap(value -> value.deviations().stream())
                .distinct().sorted().toList();
    }

    private static void printBaseline(String fixtureName, PackProbe.Analysis analysis) {
        JsonObject entry = new JsonObject();
        entry.addProperty("reportSha256", analysis.report().sha256());
        JsonObject hashes = new JsonObject();
        sourceHashes(analysis.report()).forEach(hashes::addProperty);
        entry.add("sourceHashes", hashes);
        entry.add("expectedExecutablePrograms", jsonStrings(programsWithStatus(analysis.report(),
                ConformanceReport.SupportStatus.SUPPORTED,
                ConformanceReport.SupportStatus.SUPPORTED_WITH_DEVIATION)));
        entry.add("expectedFallbackPrograms", jsonStrings(programsWithStatus(analysis.report(),
                ConformanceReport.SupportStatus.IDENTITY_FALLBACK)));
        entry.add("expectedUnsupportedPrograms", jsonStrings(programsWithStatus(analysis.report(),
                ConformanceReport.SupportStatus.UNSUPPORTED)));
        entry.add("expectedDeviations", jsonStrings(allDeviations(analysis.report())));
        System.out.println("[chimera] terrain water baseline " + fixtureName + "="
                + new GsonBuilder().setPrettyPrinting().create().toJson(entry));
    }

    private static JsonArray jsonStrings(List<String> values) {
        JsonArray result = new JsonArray();
        values.forEach(result::add);
        return result;
    }

    private static List<String> strings(JsonArray values) {
        List<String> result = new ArrayList<>();
        values.forEach(value -> result.add(value.getAsString()));
        return result;
    }

    private static void verifyModernProgram(PackPlan plan, String name) {
        PackProgramPlan program = require(plan, name);
        assertTrue(program.executable(), name + " modern program was rejected: " + program.deviations()
                + " interface=" + program.interfacePlan().deviations());
        assertTrue(program.terrainMaterial().modern(), name + " did not retain its modern material plan");
        assertTrue(program.convertedVertex() != null
                        && program.convertedVertex().startsWith("#version 460"),
                name + " modern vertex was not normalized");
        assertEquals(1, countVersionDirectives(program.convertedVertex()),
                name + " modern vertex contains duplicate version directives");
        assertTrue(program.convertedVertex().contains("in int inEntity;")
                        && program.convertedVertex().contains("in uvec2 inMidTexCoord;"),
                name + " material inputs are missing from the vertex bridge");
        assertTrue(!program.convertedVertex().contains("inMidBlock")
                        && !program.convertedVertex().contains("inTangent"),
                name + " kept inputs it never reads");
        assertTrue(program.convertedVertex().contains("layout(location = 0) out"),
                name + " shared varying locations were not emitted");
        assertTrue(program.convertedFragment() != null
                        && program.convertedFragment().contains("layout(location = 0) out vec4 fragColor"),
                name + " modern fragment output was not generated");
        assertEquals(1, countVersionDirectives(program.convertedFragment()),
                name + " modern fragment contains duplicate or misplaced version directives");
        assertTrue(program.convertedFragment().contains("layout(location = 0) in"),
                name + " shared fragment varying location was not emitted");
        assertTrue(program.deviations().contains(name.equals("gbuffers_water")
                        ? "MODERN_WATER_VERTEX_BRIDGE" : "MODERN_TERRAIN_VERTEX_BRIDGE"),
                name + " modern bridge deviation is missing");
    }

    @Test
    void formatWidths() {
        TerrainMaterialPlan every = new TerrainMaterialPlan(true, EnumSet.allOf(TerrainVertexInputs.class), List.of());
        VertexFormat format = ChimeraVertexFormats.terrainFormat(every);
        assertEquals(32, format.getVertexSize(), "every input's terrain format");
        assertTrue(format.getElementAttributeNames().contains("MidBlock"), "the format omitted MidBlock");
        var elements = format.getElements();
        assertEquals(VertexFormatElement.Type.INT, elements.get(5).type(), "the midpoint is a VulkanMod scalar INT");
        assertEquals(VertexFormatElement.Type.BYTE, elements.get(6).type(), "the normal frame is a packed BYTE word");
        assertTrue(ChimeraVertexFormats.isTerrainFormat(format));
    }

    /** Each input keeps its shader location whatever the layout leaves out. */
    @Test
    void sizedFormatKeepsFixedLocations() {
        TerrainMaterialPlan tangent = new TerrainMaterialPlan(true, Set.of(TerrainVertexInputs.TANGENT), List.of());
        VertexFormat format = ChimeraVertexFormats.terrainFormat(tangent);
        assertEquals(20, format.getVertexSize());
        assertEquals(List.of(0, 1, 2, 6), format.getElements().stream()
                .map(ChimeraVertexFormats::terrainLocation).toList());
    }

    private static int countVersionDirectives(String source) {
        return Pattern.compile("(?im)^\\s*#version\\b")
                .matcher(source == null ? "" : source)
                .results()
                .mapToInt(ignored -> 1)
                .sum();
    }

    @Test
    void legacyWidth() {
        assertEquals(16, ChimeraVertexFormats.terrainFormat(TerrainMaterialPlan.legacy()).getVertexSize(),
                "a pack that reads no input keeps the host's 16 bytes");
    }

    private static PackProgramPlan require(PackPlan plan, String name) {
        PackProgramPlan value = plan == null ? null : plan.program(name);
        if (value == null) {
            throw new AssertionError("missing program: " + name);
        }
        return value;
    }
}
