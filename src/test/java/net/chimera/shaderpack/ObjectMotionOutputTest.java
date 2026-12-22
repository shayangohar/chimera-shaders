// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.flywheel.InstancedStages;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.render.vertex.ChimeraVertexFormats;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An entity program writes its own motion as one more output, read with its depth by CameraMotion. */
final class ObjectMotionOutputTest {
    private static final VertexFormat MOVING = ChimeraVertexFormats.family(ChimeraVertexFormats.EXTENDED_ENTITY,
            true);
    private static final String ENTITIES = "gbuffers_entities";
    private static final String PARTICLES = "gbuffers_particles";
    private static final String VERTEX = """
            #version 120
            varying vec2 texcoord;
            varying vec4 tint;
            varying mat3 tbn;
            void main() {
                texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
                tint = gl_Color;
                tbn = mat3(1.0);
                gl_Position = ftransform();
            }
            """;
    private static final String FRAGMENT = """
            #version 120
            uniform sampler2D texture;
            varying vec2 texcoord;
            varying vec4 tint;
            varying mat3 tbn;
            void main() {
                /* DRAWBUFFERS:03 */
                gl_FragData[0] = texture2D(texture, texcoord) * tint;
                gl_FragData[1] = vec4(tbn[2], 1.0);
            }
            """;

    private static final String TERRAIN = "gbuffers_terrain";
    /** Grass swaying with time, its wave set in a global as BSL's and Sildurs' are. */
    private static final String SWAYING = """
            #version 120
            uniform float frameTimeCounter;
            uniform mat4 gbufferModelView;
            uniform mat4 gbufferModelViewInverse;
            attribute vec4 mc_Entity;
            varying vec2 texcoord;
            varying vec4 tint;
            float wave = frameTimeCounter * 2.0;
            void main() {
                texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
                tint = gl_Color;
                vec4 position = gbufferModelViewInverse * gl_ModelViewMatrix * gl_Vertex;
                if (mc_Entity.x == 10.0) position.x += sin(wave + position.z) * 0.1;
                gl_Position = gl_ProjectionMatrix * gbufferModelView * position;
            }
            """;
    private static final String TERRAIN_FRAGMENT = """
            #version 120
            uniform sampler2D texture;
            varying vec2 texcoord;
            varying vec4 tint;
            void main() {
                /* DRAWBUFFERS:0 */
                gl_FragData[0] = texture2D(texture, texcoord) * tint;
            }
            """;
    /** A bound stage that reads the time, as the converter leaves it. */
    private static final String SWAYING_CONVERTED = """
            #version 460
            layout(binding = 2) uniform Values { float frameTimeCounter; };
            layout(location = 0) out vec2 texcoord;
            void main() {
                texcoord = vec2(0.0);
                gl_Position = vec4(sin(frameTimeCounter));
            }
            """;

    @Test
    void theOutputFollowsTheProgramsOwnAndCompiles(@TempDir Path pack) throws IOException {
        PackPlan packPlan = entities(pack, FRAGMENT);
        PackProgramPlan plan = packPlan.program(ENTITIES);
        assertNull(ObjectMotionOutput.refusal(plan, 8));
        PackPipelines.PreparedPipeline prepared = PackPipelines.prepare(plan, packPlan.advancedResources(),
                UniformRegistry.Stage.ENTITY, PackPipelines.familyVertex(plan));
        int location = plan.geometryOutputPlan().objectMotionLocation();
        assertEquals(2, location, "after colortex0 and colortex3");
        ObjectMotionOutput.Stages written = ObjectMotionOutput.add(prepared.vertex(), prepared.fragment(), MOVING,
                location);
        assertTrue(written.vertex().contains("layout(location = 9) in vec3 ChimeraMotionDelta;"), written.vertex());
        String fields = "    mat4 TextureMat;\n    mat4 " + ObjectMotionOutput.CLIP + ";\n    mat4 "
                + ObjectMotionOutput.PREVIOUS_CLIP + ";\n};";
        assertTrue(written.vertex().contains(fields), "the host block's fields, in FIELDS order");
        assertTrue(written.fragment().contains("layout(location = 2) out uvec2 chimeraObjectMotion;"),
                written.fragment());
        compile(written.vertex(), Shaderc.shaderc_glsl_vertex_shader);
        compile(written.fragment(), Shaderc.shaderc_glsl_fragment_shader);
    }

    @Test
    void motionFollowsTheInstanceEvenOnStillTerrainAndWithoutJitter(@TempDir Path pack) throws IOException {
        boolean jitter = WorldJitter.enabled();
        boolean entities = ObjectMotionScope.entities();
        boolean terrain = ObjectMotionScope.terrain();
        try {
            WorldJitter.setEnabled(false);
            ObjectMotionScope.set(true, false);
            for (String name : List.of(TERRAIN, "gbuffers_block")) {
                PackPlan loaded = pack(pack, name, VERTEX, FRAGMENT);
                PackProgramPlan plan = loaded.program(name);
                UniformRegistry.Stage stage = FamilyAdapterRegistry.stageFor(name);
                assertTrue(PackPipelines.takesInstanceMotion(plan, stage, name));
                assertFalse(PackPipelines.takesInstanceMotion(plan, UniformRegistry.Stage.SHADOW_ENTITY, name));
                var prepared = PackPipelines.prepare(plan, loaded.advancedResources(), stage, plan.convertedVertex());
                var layout = PackPipelines.prepareLayout(prepared, name, loaded.advancedResources());
                String vertex = PackPipelines.variantInput(prepared.vertex());
                int first = layout.descriptorBindings().size();
                var stages = name.equals(TERRAIN) ? InstancedStages.aroundTerrain(vertex, first)
                        : InstancedStages.around(vertex, first);
                var written = ObjectMotionOutput.addToInstances(stages.get(InstancedStages.EMBEDDED),
                        prepared.fragment(), layout.fields(UniformRegistry.DYNAMIC_TRANSFORMS_BINDING), 2);
                compile(written.vertex(), Shaderc.shaderc_glsl_vertex_shader);
                compile(written.fragment(), Shaderc.shaderc_glsl_fragment_shader);
            }
            ObjectMotionScope.set(false, false);
            assertFalse(PackPipelines.drawsMotion());
        } finally {
            ObjectMotionScope.set(entities, terrain);
            WorldJitter.setEnabled(jitter);
        }
    }

    /** Compiled stages are kept by their text, so instances take the module the terrain program compiled. */
    @Test
    void instancesReuseTheTerrainProgramsFragment(@TempDir Path pack) throws IOException {
        PackPlan loaded = pack(pack, TERRAIN, SWAYING, TERRAIN_FRAGMENT);
        PackProgramPlan plan = loaded.program(TERRAIN);
        var prepared = PackPipelines.prepare(plan, loaded.advancedResources(), UniformRegistry.Stage.GEOMETRY,
                plan.convertedVertex());
        var layout = PackPipelines.prepareLayout(prepared, TERRAIN, loaded.advancedResources());
        var fields = layout.fields(UniformRegistry.DYNAMIC_TRANSFORMS_BINDING);
        var terrain = ObjectMotionOutput.addToTerrain(prepared.vertex(), prepared.fragment(), fields, 2);
        String instanced = InstancedStages.aroundTerrain(PackPipelines.variantInput(prepared.vertex()),
                layout.descriptorBindings().size()).get(InstancedStages.EMBEDDED);
        var instances = ObjectMotionOutput.addToInstances(instanced, prepared.fragment(), fields, 2);
        assertEquals(terrain.fragment(), instances.fragment());
        assertTrue(instances.vertex().contains("chimeraMotionClip.z = 1.0;"), "an instance always counts as moved");
        compile(instances.vertex(), Shaderc.shaderc_glsl_vertex_shader);
    }

    /** The varyings take the first locations past both stages', a matrix's three included. */
    @Test
    void theVaryingsTakeLocationsNoStageUses() {
        String vertex = """
                #version 460
                layout(location = 0) out vec2 texcoord;
                layout(location = 1) flat out mat3 tbn;
                // layout(location = 30) out vec4 retired;
                layout(location = 4) out vec4 tint[2];
                layout(location = 6) out flat highp mat4x3 light;
                layout(location = 0) in vec3 Position;
                """;
        String fragment = "layout(location = 7) noperspective in float depth;\nlayout(location = 9) out vec4 color;\n";
        assertEquals(10, ObjectMotionOutput.freeLocation(vertex, "out"), "a qualifier after out, and four columns");
        assertEquals(8, ObjectMotionOutput.freeLocation(fragment, "in"));
        assertEquals(1, ObjectMotionOutput.freeLocation(vertex, "in"));
        assertThrows(IllegalArgumentException.class, () -> ObjectMotionOutput.freeLocation(
                "layout(location = 0) out vec4 taps[COUNT];", "out"), "a size it can't read");
    }

    /** A build for depth alone reads none of the pack's varyings, and some packs leave no location free. */
    @Test
    void aVertexStageGivesUpItsVaryings() {
        String vertex = "layout(location = 0) in vec3 Position;\nlayout(location = 3) flat out float day;\n"
                + "layout (location = 27) out vec4 lights[4];\nvoid main() { day = 1.0; }\n";
        assertEquals("layout(location = 0) in vec3 Position;\nfloat day;\nvec4 lights[4];\nvoid main() { day = 1.0; }\n",
                ObjectMotionOutput.withoutVaryings(vertex));
    }

    /** Such a build cannot tell where a program that writes its own depth draws. */
    @Test
    void aProgramsOwnDepthIsOneItWrites() {
        assertTrue(PackPipelines.writesDepth("void main() { gl_FragDepth = 0.0; }"));
        assertTrue(PackPipelines.writesDepth("void main() { gl_FragDepth += 0.1; }"));
        assertFalse(PackPipelines.writesDepth("layout(depth_greater) out float gl_FragDepth;\nvoid main() {}"));
        assertFalse(PackPipelines.writesDepth("void main() { // gl_FragDepth = 0.0;\n}"));
    }

    @Test
    void aProgramThatCantTakeItSaysWhy(@TempDir Path pack) throws IOException {
        PackProgramPlan depth = entities(pack, FRAGMENT.replace("gl_FragData[1] = vec4(tbn[2], 1.0);",
                "gl_FragData[1] = vec4(tbn[2], 1.0);\n    gl_FragDepth = gl_FragCoord.z;")).program(ENTITIES);
        assertEquals("it writes its own depth", ObjectMotionOutput.refusal(depth, 8));
        assertEquals("it takes every attachment",
                ObjectMotionOutput.refusal(entities(pack, FRAGMENT).program(ENTITIES), 2));
    }

    /** Two vec4 varyings past 30 would pass NVIDIA's 32. */
    @Test
    void aStageWithNoVaryingsToSpareIsRefused() {
        String vertex = "#version 460\nlayout(binding = 0) uniform DynamicTransforms {\n    mat4 TextureMat;\n};\n"
                + "layout(location = 0) in vec3 Position;\nlayout(location = 30) out vec4 last;\nvoid main() {}\n";
        assertThrows(IllegalArgumentException.class, () -> ObjectMotionOutput.add(vertex,
                "#version 460\nvoid main() {}\n", MOVING, 1));
    }

    /** The host fills them after the block's own fields, where the shader declares them. */
    @Test
    void theFieldsFollowTheHostTransformBlock() {
        PackDescriptorLayout.UniformBlock transforms = new PackDescriptorLayout.UniformBlock(
                UniformRegistry.DYNAMIC_TRANSFORMS_BINDING, 1, 0,
                List.of(new PackDescriptorLayout.Field("mat4", "TextureMat")));
        PackDescriptorLayout.UniformBlock projection = new PackDescriptorLayout.UniformBlock(
                UniformRegistry.PROJECTION_BINDING, 1, 0, List.of(new PackDescriptorLayout.Field("mat4", "ProjMat")));
        PackDescriptorLayout extended = new PackDescriptorLayout(List.of(transforms, projection), List.of(), null)
                .withFieldsAfter(UniformRegistry.DYNAMIC_TRANSFORMS_BINDING, ObjectMotionOutput.FIELDS);
        assertEquals(List.of("TextureMat", ObjectMotionOutput.CLIP, ObjectMotionOutput.PREVIOUS_CLIP),
                extended.uniformBlocks().get(0).fields().stream().map(PackDescriptorLayout.Field::name).toList());
        assertEquals(projection, extended.uniformBlocks().get(1));
    }

    @Test
    void onlyWorldThingsWithMovesWriteIt() {
        assertTrue(ObjectMotionOutput.applies(UniformRegistry.Stage.ENTITY, MOVING));
        assertTrue(ObjectMotionOutput.applies(UniformRegistry.Stage.BLOCK, MOVING));
        assertFalse(ObjectMotionOutput.applies(UniformRegistry.Stage.ENTITY, ChimeraVertexFormats.EXTENDED_ENTITY));
        assertFalse(ObjectMotionOutput.applies(UniformRegistry.Stage.HAND, MOVING));
        assertFalse(ObjectMotionOutput.applies(UniformRegistry.Stage.SHADOW_ENTITY, MOVING));
    }

    /** The target sits after the program's own, never blends, and needs a window even beside colortex0 alone. */
    @Test
    void theTargetTakesTheNextAttachment() {
        GeometryOutputPlan own = GeometryOutputPlan.parse(ENTITIES, "/* DRAWBUFFERS:0 */", Map.of());
        assertFalse(own.requiresDynamicAttachments());
        GeometryOutputPlan withMotion = own.withObjectMotion();
        assertTrue(withMotion.requiresDynamicAttachments());
        assertEquals(1, withMotion.objectMotionLocation());
        assertArrayEquals(new int[] {PostTargetPlan.DEFAULT_FORMAT, GeometryOutputPlan.OBJECT_MOTION_FORMAT},
                withMotion.outputFormatsArray());
        assertEquals(List.of(0), withMotion.targetSlots(), "the pack's targets are unchanged");
    }

    /** Particles take it on vanilla's sheets' layout with the move after the host's four inputs; weather doesn't. */
    @Test
    void aParticleProgramTakesItOnTheMovingLayout(@TempDir Path pack) throws IOException {
        VertexFormat moving = ChimeraVertexFormats.MOVING_PARTICLE;
        assertTrue(ObjectMotionOutput.applies(UniformRegistry.Stage.PARTICLE, moving));
        assertFalse(ObjectMotionOutput.applies(UniformRegistry.Stage.PARTICLE, DefaultVertexFormat.PARTICLE));
        PackPlan packPlan = pack(pack, PARTICLES, FRAGMENT);
        PackProgramPlan plan = packPlan.program(PARTICLES);
        assertNull(ObjectMotionOutput.refusal(plan, 8));
        PackPipelines.PreparedPipeline prepared = PackPipelines.prepare(plan, packPlan.advancedResources(),
                UniformRegistry.Stage.PARTICLE, PackPipelines.familyVertex(plan));
        ObjectMotionOutput.Stages written = ObjectMotionOutput.add(prepared.vertex(), prepared.fragment(), moving,
                plan.geometryOutputPlan().objectMotionLocation());
        assertTrue(written.vertex().contains("layout(location = 4) in vec3 ChimeraMotionDelta;"), written.vertex());
        compile(written.vertex(), Shaderc.shaderc_glsl_vertex_shader);
        compile(written.fragment(), Shaderc.shaderc_glsl_fragment_shader);
    }

    /** Terrain and water take it for what the pack moves with time, from a copy run at last frame's time. */
    @Test
    void swayingTerrainTakesItFromACopyAtLastFramesTime(@TempDir Path pack) throws IOException {
        assertTrue(ObjectMotionOutput.appliesToTerrain(UniformRegistry.Stage.GEOMETRY));
        assertTrue(ObjectMotionOutput.appliesToTerrain(UniformRegistry.Stage.TRANSLUCENT));
        assertFalse(ObjectMotionOutput.appliesToTerrain(UniformRegistry.Stage.ENTITY));
        boolean jitter = WorldJitter.enabled();
        // through the pack's projection, a stage runs in GL's clip range and converts its depth after the jitter
        String glRange = SWAYING.replace("uniform mat4 gbufferModelView;",
                "uniform mat4 gbufferModelView;\nuniform mat4 gbufferProjection;")
                .replace("gl_ProjectionMatrix * gbufferModelView", "gbufferProjection * gbufferModelView");
        try {
            for (int variant = 0; variant < 4; variant++) {
                boolean jittered = variant < 2;
                boolean gl = variant % 2 == 1;
                WorldJitter.setEnabled(jittered);
                PackPlan packPlan = pack(pack, TERRAIN, gl ? glRange : SWAYING, TERRAIN_FRAGMENT);
                PackProgramPlan plan = packPlan.program(TERRAIN);
                PackPipelines.PreparedPipeline prepared = PackPipelines.prepare(plan, packPlan.advancedResources(),
                        UniformRegistry.Stage.GEOMETRY, plan.convertedVertex());
                assertNull(ObjectMotionOutput.terrainRefusal(plan, prepared.vertex(), 8));
                List<PackDescriptorLayout.Field> view = PackPipelines.prepareLayout(prepared, TERRAIN,
                        packPlan.advancedResources()).fields(UniformRegistry.DYNAMIC_TRANSFORMS_BINDING);
                ObjectMotionOutput.Stages written = ObjectMotionOutput.addToTerrain(prepared.vertex(),
                        prepared.fragment(), view, plan.geometryOutputPlan().objectMotionLocation());
                assertTrue(written.vertex().contains("    vec4 ChimeraClipJitter;\n    vec4 "
                        + ObjectMotionOutput.CLIP_SCALE + ";\n    mat4 " + ObjectMotionOutput.PREVIOUS_CLIP_MOTION
                        + ";\n    float " + ObjectMotionOutput.PREVIOUS_TIME + ";\n};"),
                        "the layout's field the stage left off, then the terrain's: " + written.vertex());
                assertTrue(written.vertex().contains(ObjectMotionOutput.PREVIOUS_TIME + " * 2.0"), "the copy's wave");
                int captured = written.vertex().indexOf("chimeraMotionClip = gl_Position * "
                        + ObjectMotionOutput.CLIP_SCALE);
                assertTrue(captured > 0 && (!jittered || captured < written.vertex().indexOf(WorldJitter.SHIFT)),
                        "this frame's clip before the jitter");
                assertEquals(jittered && gl, written.vertex().contains(
                        "chimeraLast.z = 0.5 * (chimeraLast.z + chimeraLast.w);"), "last frame's in Vulkan's range");
                if (jittered && gl) {
                    String unconverted = prepared.vertex().replace(ClipDepth.TO_VULKAN, "");
                    assertThrows(IllegalArgumentException.class, () -> ObjectMotionOutput.addToTerrain(unconverted,
                            prepared.fragment(), view, 1), "a GL-range stage that doesn't convert after the jitter");
                }
                assertTrue(written.fragment().contains("layout(location = 1) out uvec2 chimeraObjectMotion;"));
                assertTrue(written.fragment().contains("if (chimeraMotionClip.z <= 0.0) chimeraObjectMotion"),
                        "what the pack didn't move keeps the camera's");
                compile(written.vertex(), Shaderc.shaderc_glsl_vertex_shader);
                compile(written.fragment(), Shaderc.shaderc_glsl_fragment_shader);
            }
        } finally {
            WorldJitter.setEnabled(jitter);
        }
    }

    @Test
    void stillTerrainKeepsTheCamerasMotion(@TempDir Path pack) throws IOException {
        PackPlan packPlan = pack(pack, TERRAIN, VERTEX, TERRAIN_FRAGMENT);
        PackProgramPlan plan = packPlan.program(TERRAIN);
        assertEquals("nothing it draws moves on its own",
                ObjectMotionOutput.terrainRefusal(plan, plan.convertedVertex(), 8));
        assertEquals("it writes storage", ObjectMotionOutput.terrainRefusal(plan, SWAYING_CONVERTED.replace(
                "texcoord = vec2(0.0);", "texcoord = vec2(0.0);\n    imageStore(seen, ivec2(0), vec4(1.0));"), 8));
    }

    @Test
    void aStageWithoutTheBridgeIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> ObjectMotionOutput.add(
                "#version 460\nvoid main() {}\n", "#version 460\nvoid main() {}\n", MOVING, 1));
    }

    private static PackPlan entities(Path pack, String fragment) throws IOException {
        return pack(pack, ENTITIES, fragment);
    }

    /** A pack of {@link #VERTEX} and {@code fragment} as {@code name}. */
    private static PackPlan pack(Path pack, String name, String fragment) throws IOException {
        return pack(pack, name, VERTEX, fragment);
    }

    private static PackPlan pack(Path pack, String name, String vertex, String fragment) throws IOException {
        Path shaders = Files.createDirectories(pack.resolve("shaders"));
        Files.writeString(shaders.resolve(name + ".vsh"), vertex);
        Files.writeString(shaders.resolve(name + ".fsh"), fragment);
        PackPlan plan = PackProbe.analyze(pack).plan();
        PackProgramPlan program = plan.program(name);
        assertTrue(program != null && program.executable(),
                program == null ? "missing" : program.deviations().toString());
        return plan;
    }

    private static void compile(String source, int kind) {
        MemoryUtil.memFree(GlslCompiler.compile("motion", source, kind, GlslCompiler.Settings.OPTIMIZED));
    }
}
