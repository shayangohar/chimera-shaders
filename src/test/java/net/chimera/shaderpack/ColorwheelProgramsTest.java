// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.shaderpack.options.OptionDiscovery;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A pack's Colorwheel programs plan on their stand-ins' lanes under their own names, as Colorwheel 1.3.3 runs them. */
final class ColorwheelProgramsTest {
    private static final String TERRAIN_VERTEX = """
            #version 120
            varying vec2 uv;
            void main() { uv = gl_MultiTexCoord0.xy; gl_Position = ftransform(); }
            """;
    private static final String TERRAIN_FRAGMENT = """
            #version 120
            uniform sampler2D tex;
            varying vec2 uv;
            void main() { gl_FragData[0] = texture2D(tex, uv); }
            """;
    private static final String VERTEX = """
            #version 150 compatibility
            in vec4 mc_Entity;
            out vec2 uv;
            out vec4 color;
            void main() {
                uv = gl_MultiTexCoord0.xy;
                color = gl_Color * (mc_Entity.x > 0.0 ? 0.5 : 1.0);
                gl_Position = ftransform();
            }
            """;
    private static final String FRAGMENT = """
            #version 150 compatibility
            uniform sampler2D tex;
            in vec2 uv;
            in vec4 color;
            void main() {
                vec4 albedo;
                vec2 light;
                float ao;
                vec4 overlay;
                clrwl_computeFragment(texture2D(tex, uv) * color, albedo, light, ao, overlay);
                gl_FragData[0] = vec4(albedo.rgb * ao * light.x, albedo.a + overlay.a);
            }
            """;

    @Test
    void eachProgramStandsInForAnIrisLane() {
        assertEquals("gbuffers_water", FamilyAdapterRegistry.laneProgram("clrwl_gbuffers_translucent"));
        assertEquals(UniformRegistry.Stage.TRANSLUCENT, FamilyAdapterRegistry.stageFor("clrwl_gbuffers_translucent"));
        assertEquals(UniformRegistry.Stage.GEOMETRY, FamilyAdapterRegistry.stageFor("clrwl_gbuffers_damagedblock"));
        assertTrue(FamilyAdapterRegistry.isShadowTerrain("clrwl_shadow_lightning"));
        assertEquals(ColorwheelProgram.GBUFFERS, ColorwheelProgram.GBUFFERS_TRANSLUCENT.base());
        assertNull(ColorwheelProgram.SHADOW_LIGHTNING.base(), "shadow lightning has no base in Colorwheel");
        assertEquals(110801, ColorwheelProgram.SHADOW_TRANSLUCENT.phase().value(), "translucent in either pass");
        assertEquals(110806, ColorwheelProgram.GBUFFERS_DAMAGEDBLOCK.phase().value());
        assertEquals(110800, ColorwheelProgram.GBUFFERS_GLINT.phase().value(), "glint draws with the solid");
        assertEquals("gbuffers", PackResourcePlan.textureStage("clrwl_shadow"), "Iris's GBUFFERS_AND_SHADOW");
        assertTrue(SkippedPrograms.expected("clrwl_shadow", List.of("COLORWHEEL_GBUFFERS_MISSING:clrwl_shadow")));
        assertFalse(SkippedPrograms.expected("clrwl_gbuffers", List.of("PLAN_INELIGIBLE:clrwl_gbuffers",
                "COLORWHEEL_INPUT_UNSUPPORTED:clrwl_normal")), "one Chimera refuses is told");
    }

    /** As a game with Flywheel loads packs. */
    @BeforeEach
    void defineColorwheel() {
        PackEngineDefines.setColorwheel(true);
    }

    @AfterEach
    void undefineColorwheel() {
        PackEngineDefines.setColorwheel(false);
    }

    @Test
    void packsSeeColorwheelsMacrosWhileTheBackendRuns() {
        Map<String, String> macros = PackEngineDefines.standard();
        assertTrue(macros.containsKey("HAS_COLORWHEEL"));
        assertEquals("10303", macros.get("COLORWHEEL_VERSION"));
        assertEquals("110800", macros.get("CLRWL_RENDER_STAGE_SOLID"));
        assertEquals("110806", macros.get("CLRWL_RENDER_STAGE_CRUMBLING"));
        PackEngineDefines.setColorwheel(false);
        assertFalse(PackEngineDefines.standard().containsKey("HAS_COLORWHEEL"));
    }

    /** Iris without Colorwheel never reads them, and a pack's own options can test for its version. */
    @Test
    void withoutTheBackendAPacksColorwheelProgramsGoUnread(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("clrwl_gbuffers.vsh"), VERTEX);
        Files.writeString(shaders.resolve("clrwl_gbuffers.fsh"), FRAGMENT);
        Files.writeString(shaders.resolve(ColorwheelProperties.FILE), """
                #if COLORWHEEL_VERSION >= 10205
                blend.clrwl_gbuffers = off
                #endif
                """);
        PackPlan plan = PackProbe.analyze(root).plan();
        assertTrue(plan.shouldAttempt("clrwl_gbuffers"));
        assertEquals(PackBlendPlan.Mode.OFF, plan.program("clrwl_gbuffers").blendPlan().program());
        PackEngineDefines.setColorwheel(false);
        PackProbe.Analysis without = PackProbe.analyze(root);
        assertNull(without.plan().program("clrwl_gbuffers"));
        assertTrue(SkippedPrograms.expected(without.report().program("clrwl_gbuffers")), "nothing to tell the player");
    }

    /** A setting repeated in each program's file, as Mellow has them: Colorwheel adds its programs to Iris's scan. */
    @Test
    void thePlayersValuesReachWhatOnlyColorwheelProgramsInclude(@TempDir Path dir) throws IOException {
        Path shaders = Files.createDirectories(dir.resolve("Repeats/shaders/world0"));
        Path programs = Files.createDirectories(shaders.resolveSibling("program"));
        for (String program : List.of("gbuffers_terrain", "clrwl_gbuffers")) {
            Files.writeString(shaders.resolve(program + ".vsh"), VERTEX);
            Files.writeString(shaders.resolve(program + ".fsh"), "#include \"/program/" + program + ".glsl\"\n");
            Files.writeString(programs.resolve(program + ".glsl"), FRAGMENT.replace("void main",
                    "#define GLOW 1 // [1 2 3]\nvoid main"));
        }
        Files.writeString(dir.resolve("Repeats.txt"), "GLOW=3\n");
        try (PackSource.LoadResult loaded = PackSource.loadResult(dir.resolve("Repeats"))) {
            for (String program : List.of("gbuffers_terrain", "clrwl_gbuffers")) {
                String staged = Files.readString(loaded.shadersDir().resolve("program/" + program + ".glsl"));
                assertTrue(staged.contains("#define GLOW 3"), program + ":\n" + staged);
            }
        }
        PackEngineDefines.setColorwheel(false);
        assertFalse(OptionDiscovery.discover(shaders.getParent()).sourceFiles()
                .contains("/program/clrwl_gbuffers.glsl"),
                "Iris alone reads none of them");
    }

    @Test
    void seeThroughPartsBlendInDepthOrderWhereThePackAsks() {
        assertFalse(ColorwheelProperties.empty().depthOrder());
        assertTrue(properties(Map.of("oit", "True")).depthOrder());
        assertFalse(properties(Map.of("oit", "false")).depthOrder());
        assertTrue(properties(Map.of("oit.gbuffers", "true", "oit.shadow", "false")).depthOrder());
        assertFalse(properties(Map.of("oit", "true", "oit.gbuffers", "false")).depthOrder(), "its own key wins");
    }

    private static ColorwheelProperties properties(Map<String, String> values) {
        return new ColorwheelProperties(values, List.of());
    }

    /** Preprocessed like shaders.properties; only the blend keys apply, by program and colortex or shadowcolor. */
    @Test
    void colorwheelPropertiesSetBlendingAlone(@TempDir Path shaders) throws IOException {
        Files.writeString(shaders.resolve(ColorwheelProperties.FILE), """
                #ifdef ENTITY_SHADOWS_OFF
                shadow.enabled = false
                #endif
                oit = true
                blend.clrwl_gbuffers.colortex2 = off
                blend.clrwl_shadow = SRC_ALPHA ONE_MINUS_SRC_ALPHA ONE ZERO
                blend.clrwl_shadow.shadowcolor1 = off
                blend.clrwl_shadow.colortex1 = off
                blend.clrwl_unknown = off
                """);
        ColorwheelProperties properties = ColorwheelProperties.read(shaders, Map.of("ENTITY_SHADOWS_OFF", "1"));
        assertEquals("false", properties.values().get("shadow.enabled"));
        assertFalse(ColorwheelProperties.read(shaders, Map.of()).values().containsKey("shadow.enabled"));
        assertEquals(List.of("BLEND_DIRECTIVE_MALFORMED:blend.clrwl_unknown",
                "COLORWHEEL_SETTING_NOT_APPLIED:shadow.enabled"), properties.deviations(), "oit is applied");
        PackBlendPlan gbuffers = properties.blend("clrwl_gbuffers");
        assertNull(gbuffers.program());
        assertEquals(Map.of(2, PackBlendPlan.Mode.OFF), gbuffers.buffers());
        PackBlendPlan shadow = properties.blend("clrwl_shadow");
        assertEquals(Map.of(1, PackBlendPlan.Mode.OFF), shadow.buffers());
        assertTrue(shadow.program().enabled());
        assertTrue(shadow.deviations().contains("BLEND_DIRECTIVE_MALFORMED:blend.clrwl_shadow.colortex1"));
        assertFalse(properties.blend("clrwl_gbuffers_additive").overridesAnything(),
                "without a key the material's transparency blends");
        assertEquals(PackBlendPlan.Mode.OFF, properties.blend("clrwl_shadow_translucent").program(),
                "a shadow program without a key blends nothing");
    }

    @Test
    void programsPlanAndCompileApartFromTheTerrainTheyStandFor(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VERTEX);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FRAGMENT);
        for (String name : List.of("clrwl_gbuffers", "clrwl_gbuffers_translucent", "clrwl_shadow")) {
            Files.writeString(shaders.resolve(name + ".vsh"), VERTEX);
            Files.writeString(shaders.resolve(name + ".fsh"), FRAGMENT);
        }
        // Colorwheel reads neither key of shaders.properties for its programs
        Files.writeString(shaders.resolve("shaders.properties"),
                "blend.clrwl_gbuffers = ONE ONE ONE ONE\nalphaTest.clrwl_gbuffers = GREATER 0.5\n");
        Files.writeString(shaders.resolve(ColorwheelProperties.FILE),
                "blend.clrwl_gbuffers_translucent = SRC_ALPHA ONE_MINUS_SRC_ALPHA ONE ONE_MINUS_SRC_ALPHA\n");
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        PackPlan plan = analysis.plan();
        for (String name : List.of("clrwl_gbuffers", "clrwl_gbuffers_translucent", "clrwl_shadow")) {
            PackProgramPlan program = plan.program(name);
            assertTrue(plan.shouldAttempt(name), name + ": " + program.deviations());
            assertFalse(program.alphaTestPlan().active(), name + " tests no alpha itself");
            assertEquals("colorwheel", analysis.report().program(name).family());
        }
        assertFalse(plan.program("clrwl_gbuffers").blendPlan().overridesAnything());
        assertTrue(plan.program("clrwl_gbuffers_translucent").blendPlan().program().enabled());
        assertTrue(plan.program("clrwl_gbuffers").terrainMaterial().inputs().contains(TerrainVertexInputs.ENTITY));
        assertFalse(plan.terrainMaterial().inputs().contains(TerrainVertexInputs.ENTITY),
                "instances never widen the chunk layout");
        var compiled = PackCompileTest.run(root, analysis);
        assertTrue(compiled.failures().isEmpty(), compiled.failures().toString());
    }

    @Test
    void colorwheelRunsNoneWithoutClrwlGbuffers(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("clrwl_shadow.vsh"), VERTEX);
        Files.writeString(shaders.resolve("clrwl_shadow.fsh"), FRAGMENT);
        PackPlan plan = PackProbe.analyze(root).plan();
        assertFalse(plan.shouldAttempt("clrwl_shadow"));
        assertTrue(plan.program("clrwl_shadow").deviations().contains("COLORWHEEL_GBUFFERS_MISSING:clrwl_shadow"));
        // Colorwheel reads its programs through Iris, which writes a lone fragment its vertex stage
        Files.writeString(shaders.resolve("clrwl_gbuffers.fsh"), FRAGMENT);
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        assertTrue(analysis.plan().shouldAttempt("clrwl_gbuffers") && analysis.plan().shouldAttempt("clrwl_shadow"));
        assertEquals(List.of(), PackCompileTest.run(root, analysis).failures());
        Files.writeString(shaders.resolve("shaders.properties"), "program.clrwl_gbuffers.enabled = false\n");
        assertFalse(PackProbe.analyze(root).plan().shouldAttempt("clrwl_shadow"), "switched off");
    }

    /** Colorwheel serves gtexture as the material's texture, declared or not. */
    @Test
    void anUndeclaredGtextureIsTheMaterialsTexture(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("clrwl_gbuffers.vsh"), VERTEX);
        Files.writeString(shaders.resolve("clrwl_gbuffers.fsh"), FRAGMENT.replace("uniform sampler2D tex;\n", "")
                .replace("texture2D(tex, uv)", "texture2D(gtexture, uv)"));
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        PackProgramPlan program = analysis.plan().program("clrwl_gbuffers");
        assertTrue(program.executable(), program.deviations().toString());
        var compiled = PackCompileTest.run(root, analysis);
        assertTrue(compiled.failures().isEmpty(), compiled.failures().toString());
    }

    /** Colorwheel serves the ids of the part's owner in both stages, and entityColor from the part's overlay. */
    @Test
    void theOwnersIdsAndTheOverlayStandInForIrissUniforms(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("clrwl_gbuffers.vsh"), VERTEX.replace("in vec4 mc_Entity;",
                "in vec4 mc_Entity;\nuniform int entityId;").replace("mc_Entity.x > 0.0", "entityId > 0"));
        Files.writeString(shaders.resolve("clrwl_gbuffers.fsh"), FRAGMENT.replace("uniform sampler2D tex;", """
                uniform sampler2D tex;
                uniform float blockEntityId;
                uniform vec4 entityColor;
                """).replace("albedo.a + overlay.a", "blockEntityId + entityColor.a"));
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        PackProgramPlan program = analysis.plan().program("clrwl_gbuffers");
        assertTrue(program.executable(), program.deviations().toString());
        assertTrue(program.convertedVertex().contains("(chimeraVisualIds.x) > 0"), program.convertedVertex());
        assertTrue(program.convertedFragment().contains("float(chimeraVisualIds.y) + clrwl_overlayColor.a"),
                program.convertedFragment());
        var compiled = PackCompileTest.run(root, analysis);
        assertTrue(compiled.failures().isEmpty(), compiled.failures().toString());
    }

    /** A vertex stage's positions are relative to the camera, so what it takes away as the camera's is nothing. */
    @Test
    void aVertexStageMayTakeTheCameraAway(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("clrwl_gbuffers.vsh"), VERTEX.replace("color = gl_Color",
                "color = vec4(gl_Vertex.xyz - clrwl_cameraPos.xyz, 1.0) * gl_Color"));
        Files.writeString(shaders.resolve("clrwl_gbuffers.fsh"), FRAGMENT);
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        PackProgramPlan program = analysis.plan().program("clrwl_gbuffers");
        assertTrue(program.executable(), program.deviations().toString());
        assertTrue(program.convertedVertex().contains("const vec3 clrwl_cameraPos = vec3(0.0);"),
                program.convertedVertex());
        var compiled = PackCompileTest.run(root, analysis);
        assertTrue(compiled.failures().isEmpty(), compiled.failures().toString());
    }

    /** Flywheel's values reach the fragment stage under their clrwl_ names; Colorwheel's other names do not. */
    @Test
    void aProgramReadingColorwheelNamesNotServedIsRefused(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("clrwl_gbuffers.vsh"), VERTEX);
        String fragment = FRAGMENT.replace(
                "gl_FragData[0] = vec4(albedo.rgb * ao * light.x, albedo.a + overlay.a);",
                "gl_FragData[0] = albedo * NAME;");
        // Mellow reads the vertex colour
        Files.writeString(shaders.resolve("clrwl_gbuffers.fsh"), fragment.replace("NAME", "clrwl_vertexColor"));
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        assertTrue(analysis.plan().shouldAttempt("clrwl_gbuffers"),
                analysis.plan().program("clrwl_gbuffers").deviations().toString());
        var compiled = PackCompileTest.run(root, analysis);
        assertTrue(compiled.failures().isEmpty(), compiled.failures().toString());
        Files.writeString(shaders.resolve("clrwl_gbuffers.fsh"), fragment.replace("NAME", "clrwl_vertexMidMesh"));
        PackProgramPlan program = PackProbe.analyze(root).plan().program("clrwl_gbuffers");
        assertFalse(program.executable());
        assertTrue(program.deviations().contains("COLORWHEEL_INPUT_UNSUPPORTED:clrwl_vertexMidMesh"),
                program.deviations().toString());
        assertEquals(Set.of("clrwl_vertexColor"), ColorwheelStages.unservedNames("c = clrwl_vertexColor;", null, null),
                "only the fragment stage is served Flywheel's values");
        assertTrue(ColorwheelStages.unservedNames(null, null, "float clrwl_ao = 1.0; vec4 clrwl_color;").isEmpty(),
                "RenderPearl names its own variables clrwl_");
    }
}
