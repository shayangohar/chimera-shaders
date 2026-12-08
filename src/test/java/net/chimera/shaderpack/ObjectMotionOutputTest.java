// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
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

    @Test
    void aProgramThatCantTakeItSaysWhy(@TempDir Path pack) throws IOException {
        PackProgramPlan depth = entities(pack, FRAGMENT.replace("gl_FragData[1] = vec4(tbn[2], 1.0);",
                "gl_FragData[1] = vec4(tbn[2], 1.0);\n    gl_FragDepth = gl_FragCoord.z;")).program(ENTITIES);
        assertEquals("it writes its own depth", ObjectMotionOutput.refusal(depth, 8));
        assertEquals("it takes every attachment",
                ObjectMotionOutput.refusal(entities(pack, FRAGMENT).program(ENTITIES), 2));
        String crumbling = "gbuffers_damagedblock";
        assertEquals("nothing it draws moves on its own",
                ObjectMotionOutput.refusal(pack(pack, crumbling, FRAGMENT).program(crumbling), 8));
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
        Path shaders = Files.createDirectories(pack.resolve("shaders"));
        Files.writeString(shaders.resolve(name + ".vsh"), VERTEX);
        Files.writeString(shaders.resolve(name + ".fsh"), fragment);
        PackPlan plan = PackProbe.analyze(pack).plan();
        PackProgramPlan program = plan.program(name);
        assertTrue(program != null && program.executable(),
                program == null ? "missing" : program.deviations().toString());
        return plan;
    }

    private static void compile(String source, int kind) {
        MemoryUtil.memFree(GlslCompiler.compile("motion", source, kind, GlslCompiler::optimize));
    }
}
