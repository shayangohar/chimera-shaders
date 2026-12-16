// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.render.shader.GlslCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * NVIDIA's GL blend weighs a NaN by zero but Vulkan keeps it, so RenderPearl's NaN name-tag background
 * turns black. A geometry fragment therefore ends main by writing a NaN as opaque black, or nothing at alpha 0.
 */
final class NanOutputsTest {
    @Test
    void floatOutputsWriteZeroForNan() {
        String fragment = """
                #version 460
                #extension GL_AMD_gpu_shader_half_float : require
                layout(location = 0) out vec4 colortex1;
                layout(location = 1) out uvec4 colortex2;
                layout(location = 2) out f16vec3 colortex3;
                layout(location = 3) out float colortex4;
                layout(location = 4) out vec4 colortex5;
                layout(depth_unchanged) out float gl_FragDepth;
                layout(location = 0) in vec4 tint;
                void main() {
                    if (tint.a < 0.1) return;
                    colortex1 = tint / tint.a;
                    colortex2 = uvec4(1u);
                    colortex3 = f16vec3(tint.rgb);
                    colortex4 = 1.0 / tint.r;
                }
                """;
        String converted = FragmentConverter.withoutNanOutputs(fragment);
        // a NaN shows opaque black, but nothing at alpha 0, or RenderPearl's clear rain texels cover the world
        // other outputs take 0
        assertTrue(converted.contains("vec4 chimeraNoNan(vec4 value) { return any(isnan(value)) "
                        + "? (value.a == vec4(0).a ? vec4(0) : vec4(0, 0, 0, 1)) : value; }")
                        && converted.contains("f16vec3 chimeraNoNan(f16vec3 value) { return mix(value, f16vec3(0), "
                                + "isnan(value)); }")
                        && converted.contains("vec3 chimeraNoNan(vec3 value)")
                        && converted.contains("float chimeraNoNan(float value) { return mix(value, float(0), "
                                + "isnan(value)); }")
                        && converted.contains("    if (chimeraNanGuard0) colortex1 = chimeraNoNan(colortex1);\n")
                        && converted.contains("if (chimeraNanGuard2) colortex3 = chimeraNoNan(colortex3);")
                        && converted.contains("if (chimeraNanGuard3) colortex4 = chimeraNoNan(colortex4);")
                        && !converted.contains("chimeraNoNan(colortex2)"),
                converted);
        // each located output's guard is a switch pipeline creation can turn off, on unless it does
        assertTrue(converted.contains("layout(constant_id = 100) const bool chimeraNanGuard0 = true;")
                        && converted.contains("layout(constant_id = 103) const bool chimeraNanGuard3 = true;")
                        && !converted.contains("chimeraNanGuard1") && !converted.contains("chimeraNanGuard4"),
                converted);
        // an unwritten output stays unwritten: RenderPearl's undefined gl_FragDepth would break every depth test
        assertTrue(!converted.contains("chimeraNoNan(gl_FragDepth)") && !converted.contains("chimeraNoNan(colortex5)"),
                converted);
        assertTrue(converted.indexOf("colortex4 = 1.0 / tint.r;") < converted.indexOf("colortex1 = chimeraNoNan")
                        && !converted.contains("chimeraAuthoredMain"),
                "the guard ends main's own body, after its last write: " + converted);
        // on NVIDIA the half output compiles as vec3; AMD keeps it
        for (String profile : List.of("nvidia", "amd")) {
            PackDevice before = PackDevice.current();
            PackDevice.set(PackDevice.offline(profile));
            try {
                MemoryUtil.memFree(GlslCompiler.compile("nan.fsh", converted, Shaderc.shaderc_glsl_fragment_shader,
                        GlslCompiler.Settings.PLAIN));
            } finally {
                PackDevice.set(before);
            }
        }
    }

    /** An output without a location has no switch, so its guard always runs. */
    @Test
    void anUnlocatedOutputIsAlwaysGuarded() {
        String converted = FragmentConverter.withoutNanOutputs("""
                #version 460
                out vec4 color;
                void main() { color = vec4(1.0) / 0.0; }
                """);
        assertTrue(converted.contains("    color = chimeraNoNan(color);\n") && !converted.contains("constant_id"),
                converted);
    }

    /** Post passes write what they compute: only geometry programs take the epilogue. */
    @Test
    void geometryProgramsTakeItAndPostPassesDoNot(@TempDir Path root) throws Exception {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("gbuffers_textured.vsh"), """
                #version 120
                varying vec4 color;
                void main() { color = gl_Color; gl_Position = ftransform(); }
                """);
        Files.writeString(shaders.resolve("gbuffers_textured.fsh"), """
                #version 120
                varying vec4 color;
                void main() { gl_FragData[0] = color; }
                """);
        Files.writeString(shaders.resolve("composite.vsh"), """
                #version 120
                varying vec2 uv;
                void main() { uv = gl_MultiTexCoord0.xy; gl_Position = ftransform(); }
                """);
        Files.writeString(shaders.resolve("composite.fsh"), """
                #version 120
                uniform sampler2D colortex0;
                varying vec2 uv;
                void main() { gl_FragData[0] = texture2D(colortex0, uv); }
                """);
        var analysis = PackProbe.analyze(root);
        assertTrue(analysis.plan().program("gbuffers_textured").convertedFragment().contains("isnan("),
                analysis.plan().program("gbuffers_textured").convertedFragment());
        assertTrue(!analysis.plan().program("composite").convertedFragment().contains("isnan("),
                analysis.plan().program("composite").convertedFragment());
        var compiled = PackCompileTest.run(root, analysis);
        assertTrue(compiled.failures().isEmpty(), "compilation: " + compiled.failures());
    }
}
