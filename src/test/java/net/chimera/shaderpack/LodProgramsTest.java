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
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A pack's dh_* programs plan for Distant Horizons' LODs while it draws, as Iris 1.8.14 runs them, and only then. */
final class LodProgramsTest {
    private static final String TERRAIN_VERTEX = """
            #version 120
            attribute vec4 mc_Entity;
            varying vec4 color;
            void main() { color = gl_Color * mc_Entity.w; gl_Position = ftransform(); }
            """;
    private static final String TERRAIN_FRAGMENT = """
            #version 120
            varying vec4 color;
            void main() { gl_FragData[0] = color; }
            """;
    /** Everything Iris's patch serves a vertex stage, with attributes nothing feeds. */
    static final String VERTEX = """
            #version 330 compatibility
            in vec4 mc_Entity, at_tangent;
            in ivec3 at_midBlock;
            uniform mat4 dhProjection;
            out vec4 color;
            out vec2 light;
            flat out int material;
            void main() {
                vec3 normal = gl_NormalMatrix * gl_Normal;
                color = gl_Color * vec4(normal, at_tangent.w) + gl_MultiTexCoord0 * mc_Entity.x;
                light = (gl_TextureMatrix[1] * gl_MultiTexCoord2).xy + vec2(at_midBlock.xy);
                material = dhMaterialId == DH_BLOCK_WATER ? 1 : 0;
                gl_Position = dhProjection * (gl_ModelViewMatrix * gl_Vertex);
                if (material == 1) gl_Position = gl_ProjectionMatrix * gl_ModelViewMatrix * gl_Vertex;
            }
            """;
    static final String FRAGMENT = """
            #version 330 compatibility
            uniform sampler2D gtexture;
            uniform sampler2D lightmap;
            uniform sampler2D dhDepthTex1;
            uniform float dhFarPlane;
            uniform int dhRenderDistance;
            in vec4 color;
            in vec2 light;
            flat in int material;
            /* RENDERTARGETS: 0,2 */
            layout(location = 0) out vec4 albedo;
            layout(location = 1) out vec4 data;
            void main() {
                if (length(gl_FragCoord.xy) > float(dhRenderDistance)) discard;
                albedo = color * texture(gtexture, light) * texture(lightmap, light);
                if (dh_hasTexture()) albedo *= dh_sampleTexture();
                data = vec4(texelFetch(dhDepthTex1, ivec2(gl_FragCoord.xy), 0).r * dhFarPlane, material, 0.0, 1.0);
                gl_FragDepth = gl_FragCoord.z;
            }
            """;

    @BeforeEach
    void drawLods() {
        PackEngineDefines.setDistantHorizons(true);
    }

    @AfterEach
    void drawNone() {
        PackEngineDefines.setDistantHorizons(false);
    }

    /** A pack with a terrain program and {@code programs}. */
    static Path pack(Path root, String... programs) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        write(shaders, "gbuffers_terrain", TERRAIN_VERTEX, TERRAIN_FRAGMENT);
        for (String program : programs) write(shaders, program, VERTEX, FRAGMENT);
        return shaders;
    }

    static void write(Path shaders, String program, String vertex, String fragment) throws IOException {
        Files.writeString(shaders.resolve(program + ".vsh"), vertex);
        Files.writeString(shaders.resolve(program + ".fsh"), fragment);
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

    @Test
    void withoutDistantHorizonsTheProgramsAreNoLanes(@TempDir Path root) throws IOException {
        assertEquals("gbuffers_water", FamilyAdapterRegistry.laneProgram("dh_water"));
        assertEquals(UniformRegistry.Stage.TRANSLUCENT, FamilyAdapterRegistry.stageFor("dh_water"));
        assertTrue(FamilyAdapterRegistry.isShadowTerrain("dh_shadow"));
        assertFalse(SkippedPrograms.expected("dh_terrain", List.of("PLAN_INELIGIBLE:dh_terrain")));
        pack(root, "dh_terrain", "dh_water");
        assertEquals("distant_horizons", PackProbe.analyze(root).report().program("dh_terrain").family());
        drawNone();
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        assertFalse(analysis.plan().shouldAttempt("dh_terrain"));
        ConformanceReport.ProgramReport row = analysis.report().program("dh_terrain");
        assertEquals("other", row.family());
        assertTrue(row.deviations().contains("FAMILY_LANE_UNSUPPORTED:dh_terrain"), row.deviations().toString());
        assertTrue(SkippedPrograms.expected(row), "nothing to tell the player");
    }

    /** Iris's ProgramId: water and generic fall back to terrain, shadow to nothing. */
    @Test
    void waterAndGenericDrawWithTerrainsProgramWhereAPackHasNone(@TempDir Path root) throws IOException {
        Path shaders = pack(root, "dh_terrain");
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        PackPlan plan = analysis.plan();
        // each draw keeps Distant Horizons' blend, which Iris's programs leave alone
        assertEquals(PackBlendPlan.Mode.OFF, plan.program("dh_terrain").blendPlan().program());
        assertEquals(new PackBlendPlan.Mode(true, 6, 7, 1, 7), plan.program("dh_water").blendPlan().program());
        assertEquals(new PackBlendPlan.Mode(true, 6, 7, 1, 7), plan.program("dh_generic").blendPlan().program());
        assertEquals(List.of(0, 2), plan.program("dh_water").geometryOutputPlan().targetSlots());
        assertFalse(plan.shouldAttempt("dh_shadow"));
        assertEquals(List.of(), PackCompileTest.run(root, analysis).failures());

        write(shaders, "dh_water", VERTEX, FRAGMENT);
        Files.writeString(shaders.resolve("shaders.properties"), """
                blend.dh_terrain = ONE ONE ONE ONE
                blend.dh_water.colortex2 = off
                alphaTest.dh_terrain = GREATER 0.5
                """);
        plan = PackProbe.analyze(root).plan();
        assertTrue(plan.program("dh_terrain").blendPlan().program().enabled());
        PackBlendPlan.Mode[] water = plan.program("dh_water").blendPlan().attachments(List.of(0, 2));
        assertEquals(PackBlendPlan.Mode.TRANSLUCENT, water[0]);
        assertEquals(PackBlendPlan.Mode.OFF, water[1]);
        assertFalse(plan.program("dh_terrain").alphaTestPlan().active(), "Iris's patch reads no alphaTest directive");

        // a program switched off falls back as a missing one does
        Files.writeString(shaders.resolve("shaders.properties"), "program.dh_water.enabled = false\n");
        plan = PackProbe.analyze(root).plan();
        assertTrue(plan.shouldAttempt("dh_water"));
        assertEquals("dh_terrain", plan.resolution().resolution("dh_water").selectedProgram());
    }

    /** Shrimple and Alpha Piscium put a geometry stage between, in the world or the shadow map. */
    @Test
    void aGeometryStageRunsBetween(@TempDir Path root) throws IOException {
        Path shaders = pack(root);
        String fragment = """
                #version 330 compatibility
                in vec4 tint;
                /* RENDERTARGETS: 0 */
                layout(location = 0) out vec4 albedo;
                void main() { albedo = tint; }
                """;
        for (String name : List.of("dh_terrain", "dh_shadow")) {
            write(shaders, name, VERTEX, fragment);
            Files.writeString(shaders.resolve(name + ".gsh"), """
                    #version 330 compatibility
                    layout(triangles) in;
                    layout(triangle_strip, max_vertices = 3) out;
                    in vec4 color[];
                    flat in int material[];
                    out vec4 tint;
                    void main() {
                        for (int i = 0; i < 3; i++) {
                            tint = color[i] * float(material[i]);
                            gl_Position = gl_ProjectionMatrix * gl_ProjectionMatrixInverse * gl_in[i].gl_Position;
                            EmitVertex();
                        }
                        EndPrimitive();
                    }
                    """);
        }
        PackProbe.Analysis analysis = PackProbe.analyze(root);
        for (String name : List.of("dh_terrain", "dh_shadow")) {
            assertTrue(analysis.plan().shouldAttempt(name), analysis.plan().program(name).deviations().toString());
        }
        String geometry = analysis.plan().program("dh_terrain").convertedGeometry();
        assertTrue(geometry.contains("dhProjection * inverse(dhProjection)"), geometry);
        assertTrue(analysis.plan().program("dh_shadow").convertedGeometry().contains("shadowProjection"));
        assertEquals(List.of(), PackCompileTest.run(root, analysis).failures());
    }

    @Test
    void lodsLeaveTheChunksLayoutAlone(@TempDir Path root) throws IOException {
        pack(root, "dh_terrain", "dh_water", "dh_shadow");
        PackPlan plan = PackProbe.analyze(root).plan();
        assertEquals(Set.of(TerrainVertexInputs.ENTITY), plan.terrainMaterial().inputs());
        assertTrue(plan.program("dh_terrain").terrainMaterial().inputs().isEmpty());
    }

    /** DLSS upscales the LODs with the rest of the world, whose jitter they take. */
    @Test
    void lodsTakeTheJitter(@TempDir Path root) throws IOException {
        pack(root, "dh_terrain", "dh_water", "dh_generic", "dh_shadow");
        WorldJitter.setEnabled(true);
        try {
            PackProbe.Analysis analysis = PackProbe.analyze(root);
            for (String program : List.of("dh_terrain", "dh_water", "dh_generic")) {
                assertEquals(1, WorldJitter.count(analysis.plan().program(program).convertedVertex()), program);
            }
            assertEquals(0, WorldJitter.count(analysis.plan().program("dh_shadow").convertedVertex()));
            assertEquals(List.of(), PackCompileTest.run(root, analysis).failures());
        } finally {
            WorldJitter.setEnabled(false);
        }
    }

    /** What the program's own pipeline binds for the sampler {@code name}: the kind, then the resource. */
    private static String bound(PackPlan plan, String program, String name) {
        ProgramImageBindingManifest images = PackPipelines.prepare(plan.program(program), plan.advancedResources(),
                FamilyAdapterRegistry.stageFor(program), plan.program(program).convertedVertex()).imageBindings();
        int slot = plan.resources().binding(program, name).slot();
        return images.entries().stream().filter(entry -> entry.slot() == slot)
                .map(entry -> entry.kind() + " " + entry.resourceKey()).findFirst().orElse("none");
    }

    /**
     * Iris binds a white texel to LODs under each of these names (addLevelSamplers without a texture). The game's unit
     * would hold whatever was drawn before.
     */
    @Test
    void aLodsTextureIsWhite(@TempDir Path root) throws IOException {
        Path shaders = pack(root);
        for (String name : List.of("gtexture", "tex", "texture")) {
            String fragment = FRAGMENT.replace("sampler2D gtexture", "sampler2D " + name)
                    .replace("texture(gtexture, ", name.equals("texture") ? "texture2D(texture, "
                            : "texture(" + name + ", ");
            for (String program : List.of("dh_terrain", "dh_shadow")) write(shaders, program, VERTEX, fragment);
            PackPlan plan = PackProbe.analyze(root).plan();
            for (String program : List.of("dh_terrain", "dh_water", "dh_generic", "dh_shadow")) {
                assertEquals("PACK_TEXTURE generated-white", bound(plan, program, name), program + " " + name);
            }
            assertEquals("HOST_TEXTURE lightmap", bound(plan, "dh_water", "lightmap"), "the game's own");
        }
    }

    /**
     * Any other program reads the depth it names. One that draws LODs draws into the first of them, which Iris leaves
     * it to read as it is written, so it reads the copy from before the water.
     */
    @Test
    void theDepthNamesReadTheLodsDepth(@TempDir Path root) throws IOException {
        Path shaders = pack(root);
        String composite = """
                #version 330 compatibility
                uniform sampler2D %s;
                /* RENDERTARGETS: 0 */
                layout(location = 0) out vec4 color;
                void main() { color = texelFetch(%s, ivec2(gl_FragCoord.xy), 0); }
                """;
        for (String name : List.of("dhDepthTex", "dhDepthTex0", "dhDepthTex1")) {
            for (String program : List.of("dh_terrain", "dh_shadow")) {
                write(shaders, program, VERTEX, FRAGMENT.replace("dhDepthTex1", name));
            }
            Files.writeString(shaders.resolve("composite.fsh"), composite.formatted(name, name));
            PackPlan plan = PackProbe.analyze(root).plan();
            String own = "LOD_DEPTH " + (name.equals("dhDepthTex1") ? name : "dhDepthTex");
            assertEquals(own, bound(plan, "composite", name));
            assertEquals(own, bound(plan, "dh_shadow", name), "it draws into the shadow map");
            for (String program : List.of("dh_terrain", "dh_water", "dh_generic")) {
                assertEquals("LOD_DEPTH dhDepthTex1", bound(plan, program, name), program + " " + name);
            }
            assertEquals("nearest", plan.resources().binding("composite", name).filter());
        }
    }
}
