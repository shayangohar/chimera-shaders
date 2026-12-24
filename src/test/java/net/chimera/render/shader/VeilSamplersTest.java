// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import java.util.List;
import java.util.Map;
import net.vulkanmod.gl.GlProgram.LinkedProgram;
import net.vulkanmod.gl.GlProgram.ShaderSource;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter.Result;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter.Sampler;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter.Stage;
import net.vulkanmod.vulkan.shader.parser.LevititeShaderConverter.UniformField;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL20;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class VeilSamplersTest {
    private static final String VERTEX = """
            #version 410 core
            uniform sampler2D Sampler2;
            uniform sampler2D Heights;
            out vec2 uv;
            void main() {
                uv = vec2(gl_VertexID & 1, gl_VertexID & 2);
                gl_Position = vec4(uv, textureLod(Heights, uv, 0.0).r, 1.0);
            }
            """;
    private static final String FRAGMENT = """
            #version 410 core
            uniform sampler2D Screen;
            uniform sampler2D ScreenDepth;
            uniform sampler2D Noise;
            in vec2 uv;
            out vec4 fragColor;
            float grain(sampler2D from, vec2 at) {
                return texture(from, at).r;
            }
            void main() {
                vec4 base = texture (Screen, texture(ScreenDepth, uv).rg, 1.0) + texture( Screen , uv);
                fragColor = base + texelFetch(ScreenDepth, ivec2(uv), 0) * grain(Noise, uv);
            }
            """;

    /** Simulated's End sea declares one, and drew nothing. */
    @Test
    void aTextureNothingReadsIsLeftOut() {
        LinkedProgram plain = program(VERTEX.replace("gl_VertexID", "gl_VertexIndex"), FRAGMENT);
        // when this fails, VulkanMod leaves it out itself
        assertTrue(textures(LevititeShaderConverter.convert(plain)).contains("Sampler2"));
        Result converted = convert();
        assertEquals(List.of("Heights", "Screen", "ScreenDepth", "Noise"), textures(converted));
        assertFalse(converted.sources().get(Stage.VERTEX).contains("Sampler2"));
    }

    @Test
    void everyReadAllowsForATextureStoredTopRowFirst() {
        Result converted = convert();
        assertEquals(List.of("ChimeraTopFirst_Heights", "ChimeraTopFirst_Screen", "ChimeraTopFirst_ScreenDepth"),
                converted.uniforms().stream().map(UniformField::name).toList());
        String fragment = converted.sources().get(Stage.FRAGMENT);
        assertTrue(fragment.contains("Chimera_texture_Screen( Chimera_texture_ScreenDepth( uv).rg, 1.0)"
                + " + Chimera_texture_Screen( uv)"), fragment);
        assertTrue(fragment.contains("Chimera_texelFetch_ScreenDepth( ivec2(uv), 0)"), fragment);
        // through a function it cannot be told apart, so it stays as it is
        assertTrue(fragment.contains("grain(Noise, uv)"), fragment);
        compiles(converted.sources().get(Stage.VERTEX), Shaderc.shaderc_glsl_vertex_shader);
        compiles(fragment, Shaderc.shaderc_glsl_fragment_shader);
    }

    private static Result convert() {
        return VeilPrograms.convert(program(VERTEX, FRAGMENT), LevititeShaderConverter::convert);
    }

    private static List<String> textures(Result converted) {
        return converted.samplers().stream().map(Sampler::name).toList();
    }

    private static void compiles(String glsl, int stage) {
        MemoryUtil.memFree(GlslCompiler.compile("veil", glsl, stage, GlslCompiler.Settings.OPTIMIZED));
    }

    private static LinkedProgram program(String vertex, String fragment) {
        return new LinkedProgram(1, List.of(new ShaderSource(1, GL20.GL_VERTEX_SHADER, vertex, true),
                new ShaderSource(2, GL20.GL_FRAGMENT_SHADER, fragment, true)), Map.of());
    }
}
