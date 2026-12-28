// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.render.shader.GlslCompiler;
import net.chimera.testing.GpuCompute;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.lwjgl.vulkan.VK10.*;

/** Arithmetic GLSL leaves open gives a pack what NVIDIA's OpenGL driver gives it. */
final class SpirvGlMathsTest {
    /** As ComputeKernel compiles a pack's compute stage. */
    private static final GlslCompiler.Settings COMPUTE = new GlslCompiler.Settings(false, true, List.of());
    private static final String SHADER = """
            #version 460
            #extension GL_EXT_shader_explicit_arithmetic_types_float16 : enable
            layout(local_size_x = 1) in;
            layout(std430, binding = 0) readonly buffer Inputs {
                float one, two, three, negative; int five; float nan;
            };
            layout(std430, binding = 1) coherent buffer Results { float results[]; };
            shared int count;
            void main() {
                %s
            }
            """;

    @Test
    void aClampIsTakenInOpenGlsOrder() {
        // a clamp to 1 saturates, and integer constants in order leave nothing open
        for (String settled : new String[] {"clamp(two, 0.0, 1.0)", "clamp(two, 0.25, 1.0)", "clamp(two, 3.0, 1.0)",
                "float(clamp(five, 0, 4))", "clamp(vec2(two, one), 0.0, 1.0).x",
                "clamp(vec3(two), vec3(0.0, 0.5, 0.0), vec3(1.0)).y",
                "float(clamp(float16_t(two), float16_t(0.0), float16_t(1.0)))",
                "float(clamp(f16vec3(two), f16vec3(0.0), f16vec3(1.0)).x)"}) {
            for (GlslCompiler.Settings settings : List.of(GlslCompiler.Settings.OPTIMIZED, COMPUTE)) {
                int[] kept = compiled("results[0] = " + settled + ";", settings);
                assertEquals(1, clamps(kept), settled);
                assertSame(kept, SpirvGlMaths.apply(kept), settled);
            }
        }
        for (String open : new String[] {"clamp(one, three, two)", "clamp(two, -1.0, 1.0)", "clamp(two, 0.0, 9.0)",
                "clamp(vec2(one, two), vec2(0.0, 1.0), vec2(2.0, 0.0)).x", "float(clamp(five, int(three), int(two)))",
                "float(clamp(uint(five), 3u, 2u))", "float(clamp(float16_t(two), float16_t(0.0), float16_t(2.0)))"}) {
            int[] module = compiled("results[0] = " + open + ";");
            assertEquals(1, clamps(module), open);
            assertEquals(0, clamps(SpirvGlMaths.apply(module)), open);
        }
    }

    @Test
    void aClampGivesWhatOpenGlGives() {
        HeadlessVulkan.assumeEnabled();
        assertArrayEquals(new float[] {3, 4, 2, 2, 0.5F, 1}, run("""
                results[0] = clamp(one, three, two);
                results[1] = float(clamp(five, int(three) + 1, int(two)));
                results[2] = clamp(two, one, three);
                vec3 mixed = clamp(vec3(two), vec3(0.0), vec3(50.0, 0.5, 1.0));
                results[3] = mixed.x;
                results[4] = mixed.y;
                results[5] = mixed.z;
                """, 6));
    }

    /** Other vendors' drivers undo the order, as they know the bounds. */
    @Test
    void aClampedNanIsWhatNvidiasOpenGlGives() {
        HeadlessVulkan.assumeVendor(PackDevice.VENDOR_NVIDIA);
        String statements = """
                results[0] = clamp(nan, -1.0, 1.0);
                results[1] = clamp(nan, 0.0, 9.0);
                results[2] = clamp(nan, 0.0, 1.0);
                vec3 saturated = clamp(vec3(nan, two, nan), 0.0, 1.0);
                results[3] = saturated.x;
                results[4] = saturated.y;
                vec4 mixed = clamp(vec4(nan), vec4(0.0, 0.0, 0.0, 0.5), vec4(50.0, 0.5, 1.0, 1.0));
                results[5] = mixed.x;
                results[6] = mixed.y;
                results[7] = mixed.z;
                results[8] = mixed.w;
                """;
        for (GlslCompiler.Settings settings : List.of(GlslCompiler.Settings.OPTIMIZED, COMPUTE)) {
            assertArrayEquals(new float[] {1, 9, 0, 0, 1, 50, 0.5F, 0, 1}, run(statements, 9, settings), settings + "");
        }
    }

    @Test
    void aValueThatIsNotItselfIsANan() {
        HeadlessVulkan.assumeEnabled();
        assertArrayEquals(new float[] {1, 0, 1, 0, 1, 0}, run("""
                float nan = sqrt(negative) * two;
                vec3 colour = vec3(one, nan, two);
                results[0] = nan != nan ? 1.0 : 0.0;
                results[1] = nan == nan ? 1.0 : 0.0;
                results[2] = colour != colour ? 1.0 : 0.0;
                results[3] = colour == colour ? 1.0 : 0.0;
                float number = two * three;
                results[4] = number == number ? 1.0 : 0.0;
                results[5] = number != number ? 1.0 : 0.0;
                """, 6));
    }

    /** Unoptimised, as a pack's compute stages are, two reads are one value unless a write comes between them. */
    @Test
    void twoReadsAreOneValueUntilAWrite() {
        for (var reads : Map.of("v != v", 1, "v != (v = two, v)", 0, "v != two", 0, "c.x != c.x", 1, "c.x != c.y", 0,
                "c.x != (c.x = two, c.x)", 0).entrySet()) {
            int[] module = compiled("float v = one; vec2 c = vec2(one, two); results[0] = " + reads.getKey()
                    + " ? 1.0 : 0.0;", COMPUTE);
            assertEquals(reads.getValue(), nanTests(SpirvGlMaths.apply(module)), reads.getKey());
        }
    }

    /** Another invocation may write the memory between them. */
    @Test
    void aBarrierOrAnAtomicComesBetweenTwoReads() {
        String reads = "float a = results[1]; %s float b = results[1]; results[0] = a != b ? 1.0 : 0.0;";
        for (var between : Map.of("", 1, "memoryBarrierBuffer();", 0, "barrier();", 0, "atomicAdd(count, 1);", 0)
                .entrySet()) {
            int[] module = compiled(reads.formatted(between.getKey()));
            assertEquals(between.getValue(), nanTests(SpirvGlMaths.apply(module)), between.getKey());
        }
    }

    /** As Escheridia's underwater fog and the handedness of its tangents have it. */
    @Test
    void aConstantZeroDivisorOrInfinityLeavesNothingUndefined() {
        HeadlessVulkan.assumeEnabled();
        assertArrayEquals(new float[] {1, 2, 3, 1, -1, 7, 1.5F}, run("""
                vec3 colour = vec3(one, two, three);
                vec3 absorption = vec3(0.8, 0.2, 0.1);
                absorption *= 0.0;
                vec3 passed = exp(-absorption * two);
                colour = colour * passed + (colour.zxy / absorption) * (1.0 - passed);
                results[0] = colour.x;
                results[1] = colour.y;
                results[2] = colour.z;
                const float infinity = uintBitsToFloat(0x7F800000u);
                results[3] = clamp(two * infinity, -1.0, 1.0);
                results[4] = clamp(negative * infinity, -1.0, 1.0);
                vec2 quotient = min(vec2(two, three) / vec2(0.0, 2.0), vec2(7.0));
                results[5] = quotient.x;
                results[6] = quotient.y;
                """, 7));
    }

    @Test
    void finiteConstantsStay() {
        int[] module = compiled("vec2 v = vec2(one, two) / vec2(4.0, 0.5); results[0] = v.x + v.y * 3.0e38;");
        assertSame(module, SpirvGlMaths.apply(module));
    }

    private static int[] words(ByteBuffer module) {
        int[] words = new int[module.remaining() / 4];
        module.duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(words);
        return words;
    }

    private static int[] compiled(String statements) {
        return compiled(statements, GlslCompiler.Settings.OPTIMIZED);
    }

    private static int[] compiled(String statements, GlslCompiler.Settings settings) {
        ByteBuffer module = GlslCompiler.compile("maths", SHADER.formatted(statements),
                Shaderc.shaderc_glsl_compute_shader, settings);
        try {
            return words(module);
        } finally {
            MemoryUtil.memFree(module);
        }
    }

    /** How many GLSL.std.450 clamps {@code module} has. */
    private static int clamps(int[] module) {
        int count = 0;
        for (int at = 5; at < module.length; at += module[at] >>> 16) {
            if ((module[at] & 0xFFFF) == 12 && module[at + 4] >= 43 && module[at + 4] <= 45) count++;
        }
        return count;
    }

    private static int nanTests(int[] module) {
        int count = 0;
        for (int at = 5; at < module.length; at += module[at] >>> 16) if ((module[at] & 0xFFFF) == 156) count++;
        return count;
    }

    /** What {@code statements} leave in the first results on the GPU, compiled as a pack's graphics stages are. */
    private static float[] run(String statements, int results) {
        return run(statements, results, GlslCompiler.Settings.OPTIMIZED);
    }

    private static float[] run(String statements, int results, GlslCompiler.Settings settings) {
        int[] words = SpirvGlMaths.apply(compiled(statements, settings));
        ByteBuffer module = ByteBuffer.allocateDirect(words.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        module.asIntBuffer().put(words);
        int storage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera maths test", VK_QUEUE_COMPUTE_BIT);
             MemoryStack stack = MemoryStack.stackPush();
             HostBuffer inputs = new HostBuffer(gpu, 32, storage);
             HostBuffer output = new HostBuffer(gpu, 64, storage);
             GpuCompute compute = new GpuCompute(gpu, module, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                     VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)) {
            inputs.mapped.putFloat(1).putFloat(2).putFloat(3).putFloat(-1).putInt(5).putFloat(Float.NaN);
            compute.writeBuffer(0, inputs);
            compute.writeBuffer(1, output);
            compute.dispatch(gpu.begin(), 1, 1);
            gpu.submitAndWait(stack);
            float[] read = new float[results];
            output.mapped.asFloatBuffer().get(read);
            return read;
        }
    }
}
