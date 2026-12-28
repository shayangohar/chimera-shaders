// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.shader.GlslCompiler;
import net.chimera.render.shader.HostPipelineLayout;
import net.chimera.shaderpack.PackDevice;
import net.chimera.shaderpack.SpirvGlMaths;
import net.chimera.shaderpack.SpirvLocalInitializer;
import net.chimera.shaderpack.SpirvTrigPrecision;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The driver gets a pack's modules with nothing left for the SPIR-V passes to do. */
final class PackModulePassesTest {
    private static final String BODY = """
            float unset;
            if (value.y > 0.5) unset = value.x;
            result = vec4(clamp(value.x, -1.0, 1.0), sin(value.x * 12.9898 + value.y * 4.1414), unset, 1.0);
            """;
    private static final String FRAGMENT = """
            #version 460
            layout(location = 0) in vec2 value;
            layout(location = 0) out vec4 result;
            void main() { %s }
            """.formatted(BODY);
    private static final String COMPUTE = """
            #version 460
            layout(local_size_x = 1) in;
            layout(std430, binding = 0) buffer Values { vec4 result; vec2 value; };
            void main() { %s }
            """.formatted(BODY);

    @Test
    void aGraphicsStageGoesThroughAllThree() {
        checkPassed(FRAGMENT, Shaderc.shaderc_glsl_fragment_shader, GlslCompiler.Settings.OPTIMIZED,
                direct(HostPipelineLayout.packModule("passes", FRAGMENT, PackDevice.STAGE_FRAGMENT)),
                List.of(SpirvLocalInitializer::apply, SpirvTrigPrecision::apply, SpirvGlMaths::apply));
    }

    @Test
    void aComputeStageGoesThroughTwo() {
        checkPassed(COMPUTE, Shaderc.shaderc_glsl_compute_shader, new GlslCompiler.Settings(false, true, List.of()),
                ComputeKernel.module("passes", COMPUTE),
                List.of(SpirvLocalInitializer::apply, SpirvGlMaths::apply));
    }

    private static void checkPassed(String source, int kind, GlslCompiler.Settings settings, ByteBuffer module,
                                    List<UnaryOperator<ByteBuffer>> passes) {
        ByteBuffer compiled = GlslCompiler.compile("passes", source, kind, settings);
        try {
            for (int pass = 0; pass < passes.size(); pass++) {
                assertNotSame(compiled, passes.get(pass).apply(compiled), "the stage needs pass " + pass);
                assertSame(module, passes.get(pass).apply(module), "pass " + pass + " was left out");
            }
        } finally {
            MemoryUtil.memFree(compiled);
        }
    }

    private static ByteBuffer direct(byte[] module) {
        return ByteBuffer.allocateDirect(module.length).put(module).flip();
    }
}
