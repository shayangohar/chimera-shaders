// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.MixinBytecode;
import net.vulkanmod.gl.GlProgram.LinkedProgram;
import net.vulkanmod.gl.GlProgram.ShaderSource;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter.Stage;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL40;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which of the programs OpenGL links VulkanMod's own converter takes, with Chimera's help. */
final class VeilProgramsTest {
    private static final String VERTEX = """
            #version 410 core
            layout(location = 0) in vec3 Position;
            layout(location = 1) in vec2 UV;
            uniform mat4 ModelViewMat;
            uniform mat4 ProjMat;
            // out vec2 uv;
            out vec2 spare;
            out vec2 uv;
            void main() {
                gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
                spare = UV;
                uv = UV + spare;
            }
            """;
    private static final String FRAGMENT = """
            #version 410 core
            in vec2 uv;
            out vec4 fragColor;
            void main() {
                fragColor = vec4(uv, 0.0, 1.0);
            }
            """;

    @Test
    void anOutputNothingReadsNoLongerStopsAProgram() {
        LinkedProgram program = program(VERTEX, FRAGMENT);
        // when this passes, VulkanMod has fixed it
        assertThrows(IllegalArgumentException.class, () -> LevititeShaderConverter.convert(program));
        LinkedProgram taken = VeilPrograms.withoutUnreadOutputs(program);
        String vertex = LevititeShaderConverter.convert(taken).sources().get(Stage.VERTEX);
        assertFalse(vertex.contains("out vec2 spare"), vertex);
        assertTrue(vertex.contains("vec2 spare;"), "its own code still uses it: " + vertex);
        assertTrue(vertex.contains("out vec2 uv;"), vertex);
        assertEquals(program.generation(), taken.generation());
        assertEquals(program.attributeBindings(), taken.attributeBindings());
    }

    @Test
    void anInputNothingWritesStillStopsAProgram() {
        LinkedProgram program = program(VERTEX, FRAGMENT.replace("in vec2 uv;", "in vec2 uv;\nin vec2 lost;"));
        assertThrows(IllegalArgumentException.class,
                () -> LevititeShaderConverter.convert(VeilPrograms.withoutUnreadOutputs(program)));
    }

    /** Veil's own full-screen vertex stage works its corners out from the vertex's number. */
    @Test
    void aFullScreenProgramConvertsToGlslThatCompiles() {
        LinkedProgram program = program("""
                #version 410 core
                out vec2 uv;
                void main() {
                    vec2 corner = vec2(gl_VertexID & 1, gl_VertexID & 2);
                    gl_Position = vec4(corner * vec2(3.0) - vec2(1.0), 0.0, 1.0);
                    uv = corner * vec2(1.5);
                }
                """, FRAGMENT);
        var converted = VeilPrograms.convert(program, LevititeShaderConverter::convert);
        assertTrue(converted.attributes().isEmpty(), "BareDraws draws it");
        compiles(converted.sources().get(Stage.VERTEX), Shaderc.shaderc_glsl_vertex_shader);
        compiles(converted.sources().get(Stage.FRAGMENT), Shaderc.shaderc_glsl_fragment_shader);
    }

    /** As Veil writes it for Simulated's End sea. */
    @Test
    void whatAProgramReadsOfVeilsCameraBecomesUniforms() {
        String block = """
                layout(shared) uniform VeilBuffer12 {
                    mat4 ProjMat;
                    mat3 IViewRotMat;
                    vec3 CameraPosition;
                    float NearPlane;
                }%s;
                """;
        String vertex = VERTEX.replace("uniform mat4 ProjMat;", "uniform mat4 ProjMat;\n" + block.formatted(" Camera"))
                .replace("uv = UV + spare;", "uv = UV + Camera.CameraPosition.xy * Camera . NearPlane;");
        // VulkanMod refuses it as it is
        assertThrows(IllegalArgumentException.class, () -> LevititeShaderConverter.convert(
                VeilPrograms.withoutUnreadOutputs(program(vertex, FRAGMENT))));
        var converted = VeilPrograms.convert(program(VeilCamera.withoutBlock(vertex, "VeilBuffer12"), FRAGMENT),
                LevititeShaderConverter::convert);
        assertEquals(List.of("mat4 ModelViewMat", "mat4 ProjMat", "vec3 ChimeraCamera_CameraPosition",
                "float ChimeraCamera_NearPlane"), converted.uniforms().stream()
                .map(uniform -> uniform.type() + " " + uniform.name()).toList());
        compiles(converted.sources().get(Stage.VERTEX), Shaderc.shaderc_glsl_vertex_shader);
        // without an instance name its members are read by their own
        String bare = VeilCamera.withoutBlock(FRAGMENT.replace("in vec2 uv;", "in vec2 uv;\n" + block.formatted(""))
                .replace("0.0, 1.0", "NearPlane, 1.0"), "VeilBuffer12");
        assertTrue(bare.contains("uniform float ChimeraCamera_NearPlane;"), bare);
        assertTrue(bare.contains("vec4(uv, ChimeraCamera_NearPlane, 1.0)"), bare);
        // another block is not the camera's
        assertEquals(vertex, VeilCamera.withoutBlock(vertex, "VeilBuffer1"));
    }

    private static void compiles(String glsl, int stage) {
        MemoryUtil.memFree(GlslCompiler.compile("full-screen", glsl, stage, GlslCompiler.Settings.OPTIMIZED));
    }

    @Test
    void aProgramWithUniformsGetsNoOther() {
        var converted = VeilPrograms.convert(program(VERTEX, FRAGMENT), LevititeShaderConverter::convert);
        assertEquals(List.of("ModelViewMat", "ProjMat"), converted.uniforms().stream()
                .map(LevititeShaderConverter.UniformField::name).toList());
    }

    @Test
    void whatNeedsNoHelpComesBackAsItIs() {
        LinkedProgram matched = program(VERTEX.replace("out vec2 spare;", "vec2 spare;"), FRAGMENT);
        assertSame(matched, VeilPrograms.withoutUnreadOutputs(matched));
        // a fragment stage Chimera cannot read would seem to read nothing
        LinkedProgram broken = program(VERTEX, FRAGMENT + "}");
        assertSame(broken, VeilPrograms.withoutUnreadOutputs(broken));
        LinkedProgram tessellated = new LinkedProgram(1, List.of(shader(GL20.GL_VERTEX_SHADER, VERTEX),
                shader(GL40.GL_TESS_CONTROL_SHADER, ""), shader(GL40.GL_TESS_EVALUATION_SHADER, ""),
                shader(GL20.GL_FRAGMENT_SHADER, FRAGMENT)), Map.of());
        assertSame(tessellated, VeilPrograms.withoutUnreadOutputs(tessellated));
    }

    /** ChimeraVeilAttributesMixin answers the first comparison, and must leave the types' alone. */
    @Test
    void vertexAttributesAreComparedByNameBeforeType() throws IOException {
        String attribute = "net/vulkanmod/vulkan/shader/parser/LevititeShaderConverter$Attribute";
        List<String> calls = MixinBytecode.instructionsThrough(MixinBytecode.nativeClass(
                        "net/vulkanmod/compat/sable/veil/VeilProgramInputs"), "validateFormat").stream()
                .filter(MethodInsnNode.class::isInstance).map(MethodInsnNode.class::cast)
                .filter(call -> call.owner.equals(attribute) || call.name.equals("equals"))
                .map(call -> call.name).toList();
        int names = calls.indexOf("equals");
        assertEquals("name", calls.get(names - 1), calls.toString());
        assertTrue(calls.subList(names + 1, calls.size()).containsAll(List.of("type", "equals")), calls.toString());
    }

    private static LinkedProgram program(String vertex, String fragment) {
        return new LinkedProgram(7, List.of(shader(GL20.GL_VERTEX_SHADER, vertex),
                shader(GL20.GL_FRAGMENT_SHADER, fragment)), Map.of("Position", 0));
    }

    private static ShaderSource shader(int type, String source) {
        return new ShaderSource(type, type, source, true);
    }
}
