// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import net.chimera.shaderpack.GlslVendorExtensions;
import net.chimera.shaderpack.PackDevice;
import net.chimera.shaderpack.SpirvDeviceRequirements;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * Compiles GLSL to SPIR-V for Vulkan 1.2. The source goes to shaderc from the heap, since its CharSequence
 * overloads use LWJGL's 64 KB thread stack, which a pack's stage outgrows.
 */
public final class GlslCompiler {
    private static final int TARGET = Shaderc.shaderc_env_version_vulkan_1_2;
    private static final int[] WORK_GROUP_LIMITS = {Shaderc.shaderc_limit_max_compute_work_group_size_x,
            Shaderc.shaderc_limit_max_compute_work_group_size_y, Shaderc.shaderc_limit_max_compute_work_group_size_z};

    private GlslCompiler() {}

    /**
     * What shaderc is asked for beyond the target, part of a module's name in the {@link ShaderDiskCache}.
     *
     * @param bindUniforms whether it gives bindings and locations to what the source leaves without
     * @param workGroupLimit gl_MaxComputeWorkGroupSize's x, y and z; empty for shaderc's own
     */
    public record Settings(boolean optimize, boolean bindUniforms, List<Integer> workGroupLimit) {
        public static final Settings PLAIN = new Settings(false, false, List.of());
        /** As the host compiles its own shaders. */
        public static final Settings OPTIMIZED = new Settings(true, false, List.of());

        public void apply(long options) {
            if (optimize) {
                Shaderc.shaderc_compile_options_set_optimization_level(options,
                        Shaderc.shaderc_optimization_level_performance);
            }
            if (bindUniforms) {
                Shaderc.shaderc_compile_options_set_auto_bind_uniforms(options, true);
                Shaderc.shaderc_compile_options_set_auto_map_locations(options, true);
            }
            for (int axis = 0; axis < workGroupLimit.size(); axis++) {
                Shaderc.shaderc_compile_options_set_limit(options, WORK_GROUP_LIMITS[axis], workGroupLimit.get(axis));
            }
        }
    }

    /**
     * {@code kind} is a {@code shaderc_glsl_*_shader} constant. A module needing a feature the device lacks
     * fails here, as on a GL driver without it, and never reaches the driver. The caller frees the result with
     * {@link MemoryUtil#memFree}.
     *
     * @throws IllegalStateException with shaderc's report, or what the device lacks
     */
    public static ByteBuffer compile(String name, String source, int kind, Settings settings) {
        PackDevice device = PackDevice.current();
        String text = GlslVendorExtensions.forVulkan(source, device);
        byte[] bytes = ShaderDiskCache.module("target " + TARGET + ", kind " + kind + ", " + settings, text,
                () -> compiled(name, text, kind, settings));
        List<String> missing = device.missing(SpirvDeviceRequirements.of(ByteBuffer.wrap(bytes)), stage(kind));
        if (!missing.isEmpty()) {
            throw new IllegalStateException(name + ": needs " + String.join(", ", missing)
                    + ", which the device was created without");
        }
        return MemoryUtil.memAlloc(bytes.length).put(bytes).flip();
    }

    private static byte[] compiled(String name, String source, int kind, Settings settings) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        long options = Shaderc.shaderc_compile_options_initialize();
        ByteBuffer text = MemoryUtil.memUTF8(source, false);
        long result = 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            Shaderc.shaderc_compile_options_set_target_env(options,
                    Shaderc.shaderc_target_env_vulkan, TARGET);
            settings.apply(options);
            result = Shaderc.shaderc_compile_into_spv(compiler, text, kind, stack.UTF8(name), stack.UTF8("main"),
                    options);
            if (result == 0L) throw new IllegalStateException(name + ": shaderc returned no result");
            if (Shaderc.shaderc_result_get_compilation_status(result) != Shaderc.shaderc_compilation_status_success) {
                String report = Shaderc.shaderc_result_get_error_message(result);
                throw new IllegalStateException(report == null ? name + ": compilation failed" : report);
            }
            ByteBuffer module = Shaderc.shaderc_result_get_bytes(result);
            byte[] bytes = new byte[module.remaining()];
            module.get(bytes);
            return bytes;
        } finally {
            if (result != 0L) Shaderc.shaderc_result_release(result);
            MemoryUtil.memFree(text);
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    private static int stage(int kind) {
        return switch (kind) {
            case Shaderc.shaderc_glsl_vertex_shader -> PackDevice.STAGE_VERTEX;
            case Shaderc.shaderc_glsl_geometry_shader -> PackDevice.STAGE_GEOMETRY;
            case Shaderc.shaderc_glsl_compute_shader -> PackDevice.STAGE_COMPUTE;
            case Shaderc.shaderc_glsl_tess_control_shader -> PackDevice.STAGE_TESSELLATION_CONTROL;
            case Shaderc.shaderc_glsl_tess_evaluation_shader -> PackDevice.STAGE_TESSELLATION_EVALUATION;
            default -> PackDevice.STAGE_FRAGMENT;
        };
    }
}
